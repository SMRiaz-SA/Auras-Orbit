package com.lagradost.cloudstream3.desktop.pluginbrowser;

import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.graphics.Bitmap;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Comparator;
import java.util.Objects;
import java.util.concurrent.*;

public final class NetworkWebViewProof {
    private static void equal(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
    private static String next(BlockingQueue<String> q) throws Exception {
        String value = q.poll(45, TimeUnit.SECONDS);
        if (value == null) throw new AssertionError("Callback deadline");
        return value;
    }
    public static void main(String[] args) throws Exception {
        PluginBrowserEnvironmentProof.verify(Path.of(args[0]));
        BrowserSettingsProof.verify(Path.of(args[0]));
        NavigationOverrideProof.verify(Path.of(args[0]));
        Path root = Files.createTempDirectory("orbit-network-proof-");
        Path work = Files.createDirectory(root.resolve("browser"));
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ExecutorService callbacks = Executors.newSingleThreadExecutor();
        ExecutorService httpExecutor = Executors.newCachedThreadPool();
        server.setExecutor(httpExecutor);
        BlockingQueue<String> slowEntered = new LinkedBlockingQueue<>();
        CountDownLatch releaseSlow = new CountDownLatch(1);
        server.createContext("/slow", exchange -> {
            slowEntered.add(exchange.getRequestURI().getRawQuery());
            try {
                if (!releaseSlow.await(25, TimeUnit.SECONDS)) return;
                byte[] html = "<title>Late slow response</title>".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Cache-Control","no-store");
                exchange.sendResponseHeaders(200, html.length);
                try (var out = exchange.getResponseBody()) { out.write(html); }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (java.io.IOException cancelled) {
                // A stopped native request can close the loopback connection.
            } finally { exchange.close(); }
        });
        BlockingQueue<String> events = new LinkedBlockingQueue<>();
        var receivedAgent = new java.util.concurrent.atomic.AtomicReference<String>();
        server.createContext("/redirect", exchange -> {
            receivedAgent.set(exchange.getRequestHeaders().getFirst("User-Agent"));
            exchange.getResponseHeaders().set("Location", "/pages/index");
            exchange.sendResponseHeaders(302, -1); exchange.close();
        });
        server.createContext("/pages/index", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().set("Set-Cookie", "fixture=orbit; Path=/; SameSite=Lax");
            byte[] html = "<title>Network</title><script src='app.js'></script>".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, html.length);
            try (var out = exchange.getResponseBody()) { out.write(html); }
        });
        server.createContext("/pages/app.js", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "application/javascript");
            byte[] js = "document.title='Relative';window.answer=42;localStorage.setItem('fixture','stored')".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, js.length);
            try (var out = exchange.getResponseBody()) { out.write(js); }
        });
        server.createContext("/cookies", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            String cookie = exchange.getRequestHeaders().getFirst("Cookie");
            byte[] html = ("<title>" + ("fixture=orbit".equals(cookie) ? "Cookie" : "NoCookie") + "</title>").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, html.length);
            try (var out = exchange.getResponseBody()) { out.write(html); }
        });
        var baseRequests = new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/pages/inline", exchange -> {
            baseRequests.incrementAndGet();
            exchange.sendResponseHeaders(500, -1); exchange.close();
        });
        server.createContext("/pages/inline-distinct", exchange -> {
            baseRequests.incrementAndGet();
            exchange.sendResponseHeaders(500, -1); exchange.close();
        });
        var headerRequests=new java.util.concurrent.atomic.AtomicInteger();
        var headerValue=new java.util.concurrent.atomic.AtomicReference<String>();
        server.createContext("/header-proof",exchange->{
            headerValue.set(exchange.getRequestHeaders().getFirst("X-Orbit-Fixture"));
            headerRequests.incrementAndGet();
            byte[] page="<title>Header</title><a id='next' href='/cookies'>Next</a>".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","text/html; charset=utf-8");
            exchange.sendResponseHeaders(200,page.length);
            try(var out=exchange.getResponseBody()){out.write(page);}
        });
        var receivedPost=new java.util.concurrent.atomic.AtomicReference<byte[]>();
        var postMethod=new java.util.concurrent.atomic.AtomicReference<String>();
        var postType=new java.util.concurrent.atomic.AtomicReference<String>();
        server.createContext("/post-proof",exchange->{
            receivedPost.set(exchange.getRequestBody().readAllBytes());
            postMethod.set(exchange.getRequestMethod());
            postType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            byte[] html="<title>Posted</title>".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","text/html; charset=utf-8");
            exchange.sendResponseHeaders(200,html.length);
            try(var out=exchange.getResponseBody()){out.write(html);}
        });
        server.start();
        String origin = "http://127.0.0.1:" + server.getAddress().getPort();
        Path binaries = Path.of(args[0]);
        try (var owner = new InlineWebViewWorkerScope(
                () -> new InlineBrowserSession(binaries, work, true), root.resolve("context"),
                callbacks, (op, error) -> events.add("error:" + op + ":" + error.getMessage()))) {
            WebView view = new WebView(owner.context());
            view.getSettings().setJavaScriptEnabled(true);
            view.getSettings().setDomStorageEnabled(true);
            equal(true, view.getSettings().getDomStorageEnabled());
            try {
                view.getSettings().setDomStorageEnabled(false);
                throw new AssertionError("Unsupported disable claimed success");
            } catch (UnsupportedOperationException expected) {}
            String defaultAgent = view.getSettings().getUserAgentString();
            if (defaultAgent == null || defaultAgent.isBlank()) throw new AssertionError("Missing native default UA");
            view.getSettings().setUserAgentString("Orbit-Compatibility-Fixture/1.0");
            equal("Orbit-Compatibility-Fixture/1.0", view.getSettings().getUserAgentString());
            view.setWebViewClient(new WebViewClient() {
                @Override public void onPageStarted(WebView v, String url, Bitmap icon) {
                    equal(view, v); events.add("start:" + url);
                }
                @Override public void onPageFinished(WebView v, String url) {
                    equal(view, v); events.add("finish:" + url);
                }
            });
            view.loadUrl(origin + "/redirect");
            equal("start:" + origin + "/redirect", next(events));
            equal("finish:" + origin + "/pages/index", next(events));
            equal("Relative", view.getTitle());
            equal("Orbit-Compatibility-Fixture/1.0", receivedAgent.get());
            equal(origin + "/pages/index", view.getUrl());
            view.evaluateJavascript("[window.answer,location.origin,localStorage.getItem('fixture')]", events::add);
            equal("[42,\"" + origin + "\",\"stored\"]", next(events));
            view.evaluateJavascript("navigator.userAgent", events::add);
            equal("\"Orbit-Compatibility-Fixture/1.0\"", next(events));
            view.getSettings().setUserAgentString(null);
            equal(defaultAgent, view.getSettings().getUserAgentString());
            view.loadUrl(origin + "/cookies");
            equal("start:" + origin + "/cookies", next(events));
            equal("finish:" + origin + "/cookies", next(events));
            equal("Cookie", view.getTitle());
            String base = origin + "/pages/inline";
            view.loadDataWithBaseURL(base, "<title>Inline</title><script src='app.js'></script>",
                    "text/html", "UTF-8", base);
            equal("start:" + base, next(events));
            equal("finish:" + base, next(events));
            equal(base, view.getUrl());
            equal("Relative", view.getTitle());
            equal("Orbit-Compatibility-Fixture/1.0", receivedAgent.get());
            view.evaluateJavascript("[window.answer,location.origin,document.baseURI]", events::add);
            equal("[42,\"" + origin + "\",\"" + base + "\"]", next(events));
            equal(0, baseRequests.get());
            String logical=origin+"/other",distinctBase=origin+"/pages/inline-distinct";
            view.loadDataWithBaseURL(distinctBase,"<title>Distinct</title><script>window.inlineAnswer=51</script>","text/html","UTF-8",logical);
            equal("start:"+logical,next(events));equal("finish:"+logical,next(events));
            equal(logical,view.copyBackForwardList().getCurrentItem().getUrl());
            equal(logical,view.getUrl());
            view.evaluateJavascript("[window.inlineAnswer,location.origin,document.baseURI]",events::add);
            equal("[51,\""+origin+"\",\""+distinctBase+"\"]",next(events));
            equal(0,baseRequests.get());
            view.reload();
            equal("start:"+logical,next(events));equal("finish:"+logical,next(events));
            equal("Distinct",view.getTitle());equal(0,baseRequests.get());
            view.loadUrl(origin+"/cookies");
            equal("start:"+origin+"/cookies",next(events));equal("finish:"+origin+"/cookies",next(events));
            view.goBack();
            equal("start:"+logical,next(events));equal("finish:"+logical,next(events));
            view.evaluateJavascript("window.inlineAnswer",events::add);equal("51",next(events));
            equal(0,baseRequests.get());
            view.goBackOrForward(-2);
            equal("start:"+origin+"/cookies",next(events));equal("finish:"+origin+"/cookies",next(events));
            equal("Cookie",view.getTitle());
            view.goForward();
            equal("start:"+base,next(events));equal("finish:"+base,next(events));
            view.evaluateJavascript("window.answer",events::add);equal("42",next(events));
            equal(0,baseRequests.get());
            System.out.println("MIXED_INLINE_HISTORY_AND_RELOAD_PASSED");
            // Consecutive HTTP-base inline documents must be distinct native entries.
            int prior=view.copyBackForwardList().getCurrentIndex();
            view.evaluateJavascript("navigation.navigate=()=>{throw Error('page override')};true",events::add);
            equal("true",next(events));
            String sameLogical=origin+"/same-base-second";
            view.loadDataWithBaseURL(base,"<title>Same base second</title><script>window.sameAnswer=99</script>","text/html","UTF-8",sameLogical);
            equal("start:"+sameLogical,next(events));equal("finish:"+sameLogical,next(events));
            equal(prior+1,view.copyBackForwardList().getCurrentIndex());
            equal(sameLogical,view.getUrl());
            view.evaluateJavascript("[window.sameAnswer,location.href,document.baseURI]",events::add);
            equal("[99,\""+base+"\",\""+base+"\"]",next(events));
            view.goBack();
            equal("start:"+base,next(events));equal("finish:"+base,next(events));
            view.evaluateJavascript("window.answer",events::add);equal("42",next(events));
            view.goForward();
            equal("start:"+sameLogical,next(events));equal("finish:"+sameLogical,next(events));
            view.evaluateJavascript("window.sameAnswer",events::add);equal("99",next(events));
            equal(0,baseRequests.get());
            view.getSettings().setJavaScriptEnabled(false);
            String disabledLogical=origin+"/same-base-disabled";
            view.loadDataWithBaseURL(base,"<title>Script disabled</title><script>document.title='BAD'</script>","text/html","UTF-8",disabledLogical);
            equal("start:"+disabledLogical,next(events));equal("finish:"+disabledLogical,next(events));
            equal("Script disabled",view.getTitle());
            equal(prior+2,view.copyBackForwardList().getCurrentIndex());
            equal(0,baseRequests.get());
            view.getSettings().setJavaScriptEnabled(true);
            System.out.println("CONSECUTIVE_SAME_BASE_HISTORY_PASSED");

            view.loadUrl(base);
            equal("start:" + base, next(events));
            // WebView2 may signal a load failure for HTTP 500; either result
            // must prove that the one-shot inline response did not persist.
            String direct = next(events);
            if (!direct.equals("finish:" + base) && !direct.startsWith("error:load:"))
                throw new AssertionError("Unexpected direct navigation result " + direct);
            equal(1, baseRequests.get());
            String headerUrl=origin+"/header-proof";
            view.loadUrl(headerUrl,java.util.Map.of("X-Orbit-Fixture","custom-value"));
            equal("start:"+headerUrl,next(events));
            equal("finish:"+headerUrl,next(events));
            equal("custom-value",headerValue.get());
            equal("Header",view.getTitle());
            try {view.loadUrl(headerUrl,java.util.Map.of("X-Bad","a\r\nInjected: yes"));throw new AssertionError("Header injection accepted");}
            catch(IllegalArgumentException expected){}
            view.reload();
            equal("start:"+headerUrl,next(events));
            equal("finish:"+headerUrl,next(events));
            equal(2,headerRequests.get());
            view.evaluateJavascript("setTimeout(()=>document.getElementById('next').click(),300); 'scheduled'",events::add);
            equal("\"scheduled\"",next(events));
            equal("start:"+origin+"/cookies",next(events));
            equal("finish:"+origin+"/cookies",next(events));
            equal("Cookie",view.getTitle());
            equal(origin+"/cookies",view.getUrl());
            WebView second = new WebView(owner.context());
            second.getSettings().setJavaScriptEnabled(true);
            second.setWebViewClient(new WebViewClient() {
                @Override public void onPageFinished(WebView v, String url) { events.add("second:" + url); }
            });
            second.loadUrl(origin + "/cookies");
            equal("second:" + origin + "/cookies", next(events));
            equal("NoCookie", second.getTitle());
            second.evaluateJavascript("localStorage.getItem('fixture')", events::add);
            equal("null", next(events));
            // Ordinary network history: no synthetic inline history entries.
            second.setWebViewClient(new WebViewClient(){
                @Override public void onPageStarted(WebView v,String url,Bitmap icon){events.add("start:"+url);}
                @Override public void onPageFinished(WebView v,String url){events.add("finish:"+url);}
            });
            equal(false,second.canGoBack());
            equal(false,second.canGoForward());
            second.loadUrl(headerUrl);
            equal("start:"+headerUrl,next(events));
            equal("finish:"+headerUrl,next(events));
            equal(true,second.canGoBack());
            second.goBack();
            equal("start:"+origin+"/cookies",next(events));
            equal("finish:"+origin+"/cookies",next(events));
            equal(true,second.canGoForward());
            second.goForward();
            equal("start:"+headerUrl,next(events));
            equal("finish:"+headerUrl,next(events));
            equal("Header",second.getTitle());
            equal(false,second.canGoForward());
            byte[] postBody=new byte[]{97,61,0,(byte)255,38,98,61,50};
            byte[] expectedPost=postBody.clone();
            String postUrl=origin+"/post-proof";
            second.postUrl(postUrl,postBody);
            postBody[0]=0;
            equal("start:"+postUrl,next(events));
            equal("finish:"+postUrl,next(events));
            equal("POST",postMethod.get());
            equal("application/x-www-form-urlencoded",postType.get());
            if(!java.util.Arrays.equals(expectedPost,receivedPost.get()))throw new AssertionError("POST bytes changed");
            equal("Posted",second.getTitle());

            // Real top-level cancellation while the server intentionally holds
            // the response. The next navigation must not wait for that body.
            String slow=origin+"/slow?first";
            second.loadUrl(slow);
            equal("start:"+slow,next(events));
            equal("first",slowEntered.poll(10,TimeUnit.SECONDS));
            second.stopLoading();
            second.loadUrl(headerUrl);
            equal("start:"+headerUrl,events.poll(10,TimeUnit.SECONDS));
            equal("finish:"+headerUrl,events.poll(10,TimeUnit.SECONDS));
            equal("Header",second.getTitle());
            // Replacing an active load uses the same tagged cancellation path.
            slow=origin+"/slow?replacement";
            second.loadUrl(slow);
            equal("start:"+slow,next(events));
            equal("replacement",slowEntered.poll(10,TimeUnit.SECONDS));
            second.loadUrl(origin+"/cookies");
            equal("start:"+origin+"/cookies",events.poll(10,TimeUnit.SECONDS));
            equal("finish:"+origin+"/cookies",events.poll(10,TimeUnit.SECONDS));
            releaseSlow.countDown();
            if(events.poll(500,TimeUnit.MILLISECONDS)!=null)
                throw new AssertionError("Stale cancellation callback");
            equal(origin+"/cookies",second.getUrl());
            second.evaluateJavascript("document.title",events::add);
            equal("\"NoCookie\"",next(events));
            System.out.println("NAVIGATION_CANCELLATION_AND_REPLACEMENT_PASSED");
            second.evaluateJavascript("history.pushState({orbit:1},'',location.pathname+'#fixture');location.href",events::add);
            String fragment=origin+"/cookies#fixture";
            equal("\""+fragment+"\"",next(events));
            equal(fragment,second.copyBackForwardList().getCurrentItem().getUrl());
            equal(fragment,second.getUrl());
            second.goBack();
            equal("start:"+origin+"/cookies",next(events));equal("finish:"+origin+"/cookies",next(events));
            second.goForward();
            equal("start:"+fragment,next(events));equal("finish:"+fragment,next(events));
            second.evaluateJavascript("history.state.orbit",events::add);equal("1",next(events));
            System.out.println("SAME_DOCUMENT_HISTORY_PASSED");
            try { view.loadUrl("file:///C:/Windows/win.ini"); throw new AssertionError("File access accepted"); }
            catch (UnsupportedOperationException expected) {}
            owner.close();
            try (var files = Files.list(work)) {
                if (files.findAny().isPresent()) throw new AssertionError("Browser profile not cleaned");
            }
            System.out.println("NETWORK_WEBVIEW_PROOF_PASSED");
        } finally {
            releaseSlow.countDown();
            server.stop(0);
            httpExecutor.shutdownNow();
            callbacks.shutdownNow();
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
}
