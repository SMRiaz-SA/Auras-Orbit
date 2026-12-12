package com.lagradost.cloudstream3.desktop.pluginbrowser;

import android.webkit.WebViewBackend;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.*;

/**
 * Host-provisioned adapter for inline and network documents.
 * Callbacks use the caller-owned serial executor, ordinarily the worker main Looper.
 * Unsupported Android contracts fail explicitly rather than fabricating results.
 */
final class InlineWebViewBackend implements WebViewBackend {

    private final WebView owner;
    private final InlineBrowserSession browser;
    private final Executor callbacks;
    private final InlineAndroidWebView.FailureListener failures;
    private final ThreadPoolExecutor operations;
    private final CompletableFuture<Void> closed = new CompletableFuture<>();
    private final Settings settings = new Settings();
    private volatile boolean destroyed;
    private volatile String title;
    private volatile String url;
    private volatile String nativeDocumentUrl;
    private volatile String originalUrl;
    private final java.util.Map<Integer,NativeHistory.InlineEntry> inlineEntries=new java.util.HashMap<>();
    private volatile WebViewClient client;
    private volatile WebChromeClient chromeClient;
    private InlineBrowserSession.NavigationToken currentNavigation;
    private final java.util.Map<String,Object> javascriptInterfaces = new java.util.LinkedHashMap<>();
    private boolean bridgeConfigured;
    private boolean interceptionConfigured;
    // Accessed only from the serialized browser operations thread.
    private volatile boolean documentScriptEnabled;
    private volatile boolean networkDocument;
    private String priorUrl,priorNativeUrl,priorOriginalUrl,priorTitle;
    private boolean priorNetworkDocument;

    InlineWebViewBackend(WebView owner, InlineBrowserSession browser,
                                Executor serialCallbackExecutor, InlineAndroidWebView.FailureListener failureListener) {
        this.owner = Objects.requireNonNull(owner);

        this.browser = Objects.requireNonNull(browser);
        this.callbacks = Objects.requireNonNull(serialCallbackExecutor);
        this.failures = Objects.requireNonNull(failureListener);
        operations = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(16), task -> {
            Thread t = new Thread(task, "orbit-inline-webview");
            t.setDaemon(true);
            return t;
        });
        browser.setNavigationHandler(this::onNativeNavigation);
    }


    private void onNativeNavigation(InlineBrowserSession.NavigationEvent event) {
        if(destroyed)return;
        WebViewClient current=client;
        switch(event.kind()){
            case "START" -> {
                priorUrl=url;priorNativeUrl=nativeDocumentUrl;priorOriginalUrl=originalUrl;
                priorTitle=title;priorNetworkDocument=networkDocument;
                url=null; nativeDocumentUrl=null;originalUrl=event.url();title=null; networkDocument=false;
                chromeStart();
                dispatch(()->{if(current!=null)current.onPageStarted(owner,event.url(),null);});
            }
            case "FINISH" -> {
                url=event.url();nativeDocumentUrl=event.url();title=event.title();networkDocument=true;
                chromeFinish(event.title());
                dispatch(()->{if(current!=null)current.onPageFinished(owner,event.url());});
            }
            case "SOURCE" -> {
                nativeDocumentUrl=event.url();
                if(networkDocument)url=event.url();
            }
            case "TITLE" -> {
                // Dynamic native title changes for an already established document.
                if (Objects.equals(nativeDocumentUrl, event.url()) && !Objects.equals(title, event.title())) {
                    title = event.title();
                    chromeTitle(event.title());
                }
            }
            case "OVERRIDDEN" -> {
                url=priorUrl;nativeDocumentUrl=priorNativeUrl;originalUrl=priorOriginalUrl;title=priorTitle;
                networkDocument=priorNetworkDocument;
            }
            case "CANCELLED" -> { url=null;title=null;networkDocument=false;documentScriptEnabled=false; }
            case "ERROR","LOADERROR" -> {
                url=null;title=null;networkDocument=false;
                reportNavigationError(current,event);
                if(event.kind().equals("ERROR"))dispatch(()->failures.failed("navigation",new IOException("Native navigation failed")));
            }
            default -> throw new IllegalArgumentException("Unknown navigation event");
        }
    }

    private void reportNavigationError(WebViewClient current,InlineBrowserSession.NavigationEvent event){
        if(current==null||event.url().isEmpty())return;
        String[] fields=event.title().split("\n",-1);
        int nativeCode=-1;
        try{nativeCode=Integer.parseInt(fields[0]);}catch(NumberFormatException ignored){}
        final int code=switch(nativeCode){
            case 1,2,3,4,5 -> WebViewClient.ERROR_FAILED_SSL_HANDSHAKE;
            case 6,12 -> WebViewClient.ERROR_CONNECT;
            case 7 -> WebViewClient.ERROR_TIMEOUT;
            case 8,9,10,11 -> WebViewClient.ERROR_IO;
            case 13 -> WebViewClient.ERROR_HOST_LOOKUP;
            case 15 -> WebViewClient.ERROR_REDIRECT_LOOP;
            case 17 -> WebViewClient.ERROR_AUTHENTICATION;
            case 18 -> WebViewClient.ERROR_PROXY_AUTHENTICATION;
            default -> WebViewClient.ERROR_UNKNOWN;
        };
        final String description="Native WebView navigation error ("+nativeCode+")";
        if(fields.length!=3||fields[1].isEmpty()||!fields[2].matches("[01]{2}")){
            dispatch(()->current.onReceivedError(owner,code,description,event.url()));return;
        }
        var request=new NativeResourceRequest(android.net.Uri.parse(event.url()),fields[1],true,
                fields[2].charAt(0)=='1',fields[2].charAt(1)=='1',false,java.util.Map.of());
        var error=new android.webkit.WebResourceError(){
            @Override public int getErrorCode(){return code;}
            @Override public CharSequence getDescription(){return description;}
        };
        dispatch(()->current.onReceivedError(owner,request,error));
    }
    @Override public Settings getSettings() { return settings; }
    public String getTitle() { return title; }
    public String getUrl() { return url; }
    @Override public String getOriginalUrl(){return originalUrl;}

    @Override public void setWebViewClient(WebViewClient client) { this.client = client; }
    @Override public WebViewClient getWebViewClient() { return client; }

    /**
     * UTF-8 inline HTML supports opaque origins and, in network mode, identical HTTP base/history URLs. Distinct history URLs, MIME types and encodings remain unsupported.
     */
    public void loadDataWithBaseURL(String baseUrl, String data, String mimeType,
                                    String encoding, String historyUrl) {
        final String base;
        if (opaque(baseUrl)) base = null;
        else {
            if (!browser.networkEnabled() || baseUrl == null)
                throw unsupported("HTTP inline base");
            java.net.URI uri = java.net.URI.create(baseUrl);
            if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawFragment() != null ||
                    !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme())))
                throw unsupported("non-HTTP inline base");
            if (uri.getRawPath().isEmpty())
                throw unsupported("inline base requires explicit path");
            base = uri.toASCIIString();
        }
        final String logicalUrl=historyUrl==null?"about:blank":historyUrl;
        java.net.URI historyUri=java.net.URI.create(logicalUrl);
        if(!historyUri.isAbsolute())throw new IllegalArgumentException("History URL must be absolute");
        if (mimeType != null && !mimeType.equalsIgnoreCase("text/html"))
            throw unsupported("MIME type");
        if (encoding != null && !encoding.equalsIgnoreCase("UTF-8"))
            throw unsupported("encoding");
        Objects.requireNonNull(data);
        if (data.indexOf('\0') >= 0 || data.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 256 * 1024)
            throw new IllegalArgumentException("Inline HTML exceeds supported payload");
        final boolean enableScript = settings.getJavaScriptEnabled();
        enqueueNavigation("load", token -> {
            url = null;
            title = null;
            documentScriptEnabled = false;
            networkDocument = false;
            WebViewClient current = client;
            String requested = logicalUrl;
            originalUrl=logicalUrl;
            chromeStart();
            dispatch(() -> { if (current != null) current.onPageStarted(owner, requested, null); });
            applyJavascriptInterfaces();
            browser.setScriptEnabled(enableScript);
            NativeHistory.Snapshot previous=null;
            if(base==null)browser.loadHtml(data,token);
            else if(base.equals(nativeDocumentUrl)){
                previous=readHistory();
                var json=new com.fasterxml.jackson.databind.ObjectMapper();
                var frame=json.readTree(browser.frameTree()).path("frameTree").path("frame").path("id");
                if(!frame.isTextual())throw new IOException("Missing native main-frame identity");
                var context=json.readTree(browser.isolatedWorld(frame.textValue())).path("executionContextId");
                if(!context.isIntegralNumber()||!context.canConvertToInt()||context.intValue()<=0)
                    throw new IOException("Missing isolated navigation context");
                browser.pushHtmlWithBase(context.intValue(),base,data,token);
            }else browser.loadHtmlWithBase(base,data,token);
            token.check();
            String actualSource=browser.source();
            String actualTitle=browser.title();
            NativeHistory.Snapshot history=readHistory();
            if(history.current()==null||!(actualSource.equals(history.current().nativeUrl())||(base==null&&actualSource.equals("about:blank")&&history.current().nativeUrl().startsWith("data:"))))
                throw new IOException("Inline navigation history identity unavailable");
            if(previous!=null&&(previous.current()==null||history.index()!=previous.index()+1||
                    history.current().id()==previous.current().id()))
                throw new IOException("Native same-base navigation did not push a new entry");
            token.check();
            inlineEntries.put(history.current().id(),new NativeHistory.InlineEntry(base,data,logicalUrl));
            nativeDocumentUrl=actualSource;
            title=actualTitle;
            url=logicalUrl;
            String finalUrl=logicalUrl;
            documentScriptEnabled = enableScript;
            chromeFinish(title);
            dispatch(() -> { if (current != null) current.onPageFinished(owner, finalUrl); });
        });
    }

    private static boolean opaque(String url) {
        return url == null || url.equals("about:blank");
    }

    @Override public void loadUrl(String url) { loadUrl(url,java.util.Map.of()); }
    @Override public void loadUrl(String url,java.util.Map<String,String> headers) {
        Objects.requireNonNull(headers);
        StringBuilder headerBlock=new StringBuilder();
        headers.forEach((name,value)->{
            Objects.requireNonNull(name); Objects.requireNonNull(value);
            if(!name.matches("[!#$%&'*+.^_\u0060|~0-9A-Za-z-]+") ||
                    value.chars().anyMatch(ch -> ch<32 && ch!=9 || ch==127))
                throw new IllegalArgumentException("Invalid HTTP header");
            headerBlock.append(name).append(": ").append(value).append("\r\n");
        });
        String nativeHeaders=headerBlock.toString();
        if (!"about:blank".equals(url)) {
            if (!browser.networkEnabled()) throw unsupported("navigation");
            java.net.URI target = java.net.URI.create(Objects.requireNonNull(url));
            if (target.getHost() == null || !("http".equalsIgnoreCase(target.getScheme()) ||
                    "https".equalsIgnoreCase(target.getScheme())))
                throw unsupported("non-HTTP navigation");
            String requested = target.toASCIIString();
            boolean enableScript = settings.getJavaScriptEnabled();
            enqueueNavigation("load", token -> {
                this.url = null;
                title = null;
                documentScriptEnabled = false;
                networkDocument=false;
                WebViewClient current = client;
                chromeStart();
            dispatch(() -> { if (current != null) current.onPageStarted(owner, requested, null); });
                applyJavascriptInterfaces();
                browser.setScriptEnabled(enableScript);
                if(nativeHeaders.isEmpty()) browser.navigate(requested,token);
                else browser.navigate(requested,nativeHeaders,token);
                token.check();
                String finalUrl = browser.source();
                String actualTitle = browser.title();
                token.check();
                title = actualTitle;
                this.url = finalUrl;
                nativeDocumentUrl=finalUrl;originalUrl=requested;
                networkDocument=true;
                documentScriptEnabled = enableScript;
                chromeFinish(title);
            dispatch(() -> { if (current != null) current.onPageFinished(owner, finalUrl); });
            });
            return;
        }
        if(!nativeHeaders.isEmpty())throw unsupported("headers on about:blank");
        loadDataWithBaseURL(null, "", "text/html", "UTF-8", null);
    }

    @Override public void evaluateJavascript(String script, ValueCallback<String> resultCallback) {
        Objects.requireNonNull(script);
        if (script.indexOf('\0') >= 0 || script.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 256 * 1024)
            throw new IllegalArgumentException("Script exceeds supported payload");
        final boolean enabledAtRequest = settings.getJavaScriptEnabled();
        enqueue("evaluate", () -> {
            // WebView2 applies the script setting to document navigation.
            // Do not evaluate on a document loaded with scripts disabled.
            if (!enabledAtRequest || !documentScriptEnabled || url == null)
                throw new IOException("Script evaluation unavailable for this document");
            String result = browser.evaluate(script);
            dispatch(() -> { if (resultCallback != null) resultCallback.onReceiveValue(result); });
        });
    }

    @Override public synchronized void setWebChromeClient(WebChromeClient client) {
        if (destroyed) throw new IllegalStateException("WebView destroyed");
        chromeClient = client;
        enqueue("chrome", () -> browser.setChromeEventsEnabled(client != null));
    }
    @Override public WebChromeClient getWebChromeClient() { return chromeClient; }

    // Only report actual known navigation milestones. WebView2 does not
    // expose Android Chromium's fractional progress estimator.
    private void chromeStart() { chromeProgress(0); }
    private void chromeFinish(String actualTitle) {
        chromeTitle(actualTitle);
        chromeProgress(100);
    }
    private void chromeProgress(int progress) {
        WebChromeClient current = chromeClient;
        if (current != null) dispatch(() -> {
            if (chromeClient == current) current.onProgressChanged(owner, progress);
        });
    }
    private void chromeTitle(String actualTitle) {
        WebChromeClient current = chromeClient;
        if (current != null) dispatch(() -> {
            if (chromeClient == current) current.onReceivedTitle(owner, actualTitle);
        });
    }
    @Override public synchronized void addJavascriptInterface(Object object, String name) {
        if (destroyed) throw new IllegalStateException("WebView destroyed");
        if (!browser.networkEnabled()) throw unsupported("JavaScript interface");
        Objects.requireNonNull(name);
        if (object != null) javascriptInterfaces.put(name,object);
    }
    @Override public synchronized void removeJavascriptInterface(String name) {
        if (destroyed) throw new IllegalStateException("WebView destroyed");
        if (!browser.networkEnabled()) throw unsupported("JavaScript interface");
        javascriptInterfaces.remove(name);
    }
    private void applyJavascriptInterfaces() throws IOException {
        WebViewClient current=client;
        boolean intercept=false;
        if(browser.networkEnabled()&&current!=null){
            try {intercept=current.getClass().getMethod("shouldInterceptRequest",WebView.class,String.class).getDeclaringClass()!=WebViewClient.class||
                    current.getClass().getMethod("shouldInterceptRequest",WebView.class,android.webkit.WebResourceRequest.class).getDeclaringClass()!=WebViewClient.class;}
            catch(NoSuchMethodException e){throw new IOException("Missing WebViewClient interception ABI",e);}
        }
        boolean override=false;
        if(browser.networkEnabled()&&current!=null){
            try{override=current.getClass().getMethod("shouldOverrideUrlLoading",WebView.class,String.class).getDeclaringClass()!=WebViewClient.class||
                current.getClass().getMethod("shouldOverrideUrlLoading",WebView.class,android.webkit.WebResourceRequest.class).getDeclaringClass()!=WebViewClient.class;}
            catch(NoSuchMethodException e){throw new IOException("Missing WebViewClient navigation ABI",e);}
        }
        browser.setNavigationOverride(override?this::decideNavigation:null);
        if(intercept||override||interceptionConfigured){
            browser.configureRequestInterception(intercept||override?request->{
                WebViewClient active=client;
                var response=destroyed||active==null?null:active.shouldInterceptRequest(owner,request);
                return response==null?null:new InlineBrowserSession.InterceptedResponse(
                    response.getMimeType(),response.getEncoding(),response.getStatusCode(),response.getReasonPhrase(),
                    response.getResponseHeaders(),response.getData());
            }:null);
            interceptionConfigured=intercept||override;
        }
        java.util.Map<String,Object> objects;
        synchronized (this) { objects = java.util.Map.copyOf(javascriptInterfaces); }
        if (objects.isEmpty() && !bridgeConfigured) return;
        var table = new JavaScriptInterfaceTable(objects);
        browser.configureBridge(table.script(), table::invoke);
        bridgeConfigured = !objects.isEmpty();
    }
    private boolean decideNavigation(NativeResourceRequest request){
        // Android's navigation callback runs on the view owner executor.
        // Do not permit synchronous browser queries while native awaits a decision.
        var result=new CompletableFuture<Boolean>();
        callbacks.execute(()->InlineBrowserSession.runOverrideCallback(()->{
            if(result.isCancelled())return;
            try{
                WebViewClient active=client;
                result.complete(destroyed||active!=null&&active.shouldOverrideUrlLoading(owner,request));
            }catch(RuntimeException failure){result.completeExceptionally(failure);}
        }));
        try{return result.get(10,TimeUnit.SECONDS);}
        catch(InterruptedException e){result.cancel(false);Thread.currentThread().interrupt();throw new IllegalStateException("Navigation decision interrupted",e);}
        catch(ExecutionException|TimeoutException e){result.cancel(false);throw new IllegalStateException("Navigation decision unavailable",e);}
    }
    @Override public void postUrl(String target,byte[] data) {
        Objects.requireNonNull(data);
        java.net.URI uri=java.net.URI.create(Objects.requireNonNull(target));
        if(uri.getHost()==null||!("http".equalsIgnoreCase(uri.getScheme())||"https".equalsIgnoreCase(uri.getScheme())))
            throw unsupported("non-HTTP POST");
        if(!browser.networkEnabled())throw unsupported("POST navigation");
        String requested=uri.toASCIIString();
        byte[] copy=data.clone();
        if(requested.length()+1L+2L*copy.length>256*1024)throw new IllegalArgumentException("POST exceeds existing transport payload");
        boolean scripts=settings.getJavaScriptEnabled();
        enqueueNavigation("post",token->{
            url=null;title=null;networkDocument=false;documentScriptEnabled=false;
            WebViewClient current=client;
            chromeStart();
            dispatch(()->{if(current!=null)current.onPageStarted(owner,requested,null);});
            applyJavascriptInterfaces();browser.setScriptEnabled(scripts);
            browser.post(requested,copy,token);
            token.check();
            String finalUrl=browser.source();
            String actualTitle=browser.title();token.check();
            title=actualTitle;url=finalUrl;nativeDocumentUrl=finalUrl;originalUrl=requested;networkDocument=true;documentScriptEnabled=scripts;
            chromeFinish(title);
            dispatch(()->{if(current!=null)current.onPageFinished(owner,finalUrl);});
        });
    }
    private NativeHistory.Snapshot readHistory() throws IOException {
        var history=NativeHistory.parse(browser.historyJson(),inlineEntries);
        var liveIds=history.entries().stream().map(NativeHistory.Entry::id).collect(java.util.stream.Collectors.toSet());
        inlineEntries.keySet().retainAll(liveIds);
        return history;
    }
    private NativeHistory.Snapshot queryHistory(){
        if(destroyed||InlineBrowserSession.inBridgeCall())throw new IllegalStateException("History query unavailable");
        try{return operations.submit(this::readHistory).get(35,TimeUnit.SECONDS);}
        catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException("History interrupted",e);}
        catch(ExecutionException|TimeoutException e){throw new IllegalStateException("Native history unavailable",e);}
    }
    @Override public android.webkit.WebBackForwardList copyBackForwardList(){return queryHistory().androidList();}
    @Override public boolean canGoBackOrForward(int steps){return queryHistory().offset(steps)!=null;}
    @Override public boolean canGoBack(){return canGoBackOrForward(-1);}
    @Override public boolean canGoForward(){return canGoBackOrForward(1);}
    @Override public void goBack(){goBackOrForward(-1);}
    @Override public void goForward(){goBackOrForward(1);}
    @Override public void clearHistory(){
        enqueue("clearHistory",()->{
            NativeHistory.Entry before=readHistory().current();
            browser.clearHistory();
            NativeHistory.Snapshot after=readHistory();
            if(before!=null&&(after.entries().size()!=1||after.current()==null||
                    !before.nativeUrl().equals(after.current().nativeUrl())))
                throw new IOException("Native history clear did not retain current document");
            if(before!=null&&before.inline()!=null)inlineEntries.put(after.current().id(),before.inline());
        });
    }
    @Override public void goBackOrForward(int steps){
        if(steps==0)return;
        boolean scripts=settings.getJavaScriptEnabled();
        enqueueNavigation("history",token->{
            NativeHistory.Entry target=readHistory().offset(steps);
            if(target==null)return;
            WebViewClient current=client;
            chromeStart();
            dispatch(()->{if(current!=null)current.onPageStarted(owner,target.url(),null);});
            applyJavascriptInterfaces();browser.setScriptEnabled(scripts);
            NativeHistory.InlineEntry inline=target.inline();
            browser.goToHistory(target.id(),target.kind(),inline==null?null:inline.base(),inline==null?null:inline.html(),token);
            token.check();
            NativeHistory.Entry landed=readHistory().current();
            if(landed==null||landed.id()!=target.id())throw new IOException("Native history traversed to unexpected entry");
            String actualSource=browser.source(),actualTitle=browser.title();token.check();
            nativeDocumentUrl=actualSource;url=landed.url();originalUrl=landed.original();
            title=actualTitle;networkDocument=landed.kind().equals("network");documentScriptEnabled=scripts;
            String finalUrl=url;
            chromeFinish(title);
            dispatch(()->{if(current!=null)current.onPageFinished(owner,finalUrl);});
        });
    }
    @Override public synchronized void stopLoading() {
        if (destroyed) return;
        cancelCurrentNavigation();
        try { browser.stopAutonomousNavigation(); }
        catch (IOException failure) { dispatch(() -> failures.failed("stopLoading",failure)); }
    }
    private void cancelCurrentNavigation() {
        try { browser.cancelNavigation(currentNavigation); }
        catch (IOException failure) { dispatch(() -> failures.failed("stopLoading",failure)); }
    }
    @FunctionalInterface private interface NavigationOperation {
        void run(InlineBrowserSession.NavigationToken token) throws IOException;
    }
    private synchronized void enqueueNavigation(String name, NavigationOperation operation) {
        if (destroyed) throw new IllegalStateException("WebView destroyed");
        cancelCurrentNavigation();
        var token = new InlineBrowserSession.NavigationToken();
        currentNavigation = token;
        enqueue(name, () -> {
            try {
                token.check();
                operation.run(token);
            } catch (InlineBrowserSession.NavigationCancelledException expected) {
                // Explicitly stopped or replaced; never report this as a worker failure.
            } finally { token.finished = true; }
        });
    }
    @Override public void reload() {
        enqueueNavigation("reload",token->{
            NativeHistory.Entry currentEntry=readHistory().current();
            if(currentEntry==null)return;
            String requested=currentEntry.url();
            WebViewClient current=client;
            boolean scripts=settings.getJavaScriptEnabled();
            chromeStart();
            dispatch(()->{if(current!=null)current.onPageStarted(owner,requested,null);});
            applyJavascriptInterfaces();
            browser.setScriptEnabled(scripts);
            NativeHistory.InlineEntry inline=currentEntry.inline();
            if(inline!=null&&inline.base()!=null)browser.reloadInline(inline.base(),inline.html(),token);
            else browser.reloadNetwork(token);
            token.check();
            NativeHistory.Entry landed=readHistory().current();
            if(landed==null)throw new IOException("Reload lost native history entry");
            if(inline!=null)inlineEntries.put(landed.id(),inline);
            String actualSource=browser.source(),actualTitle=browser.title();token.check();
            String finalUrl=inline!=null?inline.logicalUrl():landed.url();
            nativeDocumentUrl=actualSource;url=finalUrl;originalUrl=inline!=null?inline.logicalUrl():landed.original();
            title=actualTitle;documentScriptEnabled=scripts;networkDocument=landed.kind().equals("network")&&inline==null;
            chromeFinish(title);
            dispatch(()->{if(current!=null)current.onPageFinished(owner,finalUrl);});
        });
    }

    @Override public void clearCache(boolean includeDiskFiles) {
        if(!browser.networkEnabled()||!includeDiskFiles)throw unsupported("memory-only cache clearing");
        enqueue("clearCache",browser::clearBrowserCache);
    }
    private static UnsupportedOperationException unsupported(String operation) {
        return new UnsupportedOperationException("Inline WebView does not implement " + operation);
    }

    @FunctionalInterface private interface IoOperation { void run() throws IOException; }
    private synchronized void enqueue(String name, IoOperation operation) {
        if (destroyed) throw new IllegalStateException("WebView destroyed");
        try {
            operations.execute(() -> {
                if (destroyed) return;
                try {
                    operation.run();
                } catch (IOException failure) {
                    dispatch(() -> failures.failed(name, failure));
                } catch (RuntimeException failure) {
                    dispatch(() -> failures.failed(name, new IOException("Browser operation failed", failure)));
                }
            });
        } catch (RejectedExecutionException rejected) {
            throw new IllegalStateException("WebView operation queue full", rejected);
        }
    }

    private void dispatch(Runnable action) {
        if (!destroyed) callbacks.execute(() -> { if (!destroyed) action.run(); });
    }

    @Override public synchronized void destroy() {
        if (destroyed) return;
        cancelCurrentNavigation();
        destroyed = true;
        operations.getQueue().clear();
        operations.execute(() -> {
            try { browser.close(); closed.complete(null); }
            catch (RuntimeException failure) { closed.completeExceptionally(failure); }
        });
        operations.shutdown();
    }

    /** Test/host lifecycle signal, not part of Android's public contract. */
    public CompletionStage<Void> whenClosed() { return closed.minimalCompletionStage(); }

    public final class Settings extends WebSettings {
        private volatile boolean javascript;
        private volatile int cacheMode=LOAD_DEFAULT;
        @Override public boolean getJavaScriptEnabled() { return javascript; }
        @Override public void setJavaScriptEnabled(boolean enabled) {
            if (destroyed) throw new IllegalStateException("WebView destroyed");
            javascript = enabled;
        }
        // No unsupported Android settings are silently accepted by this adapter.
        // Chromium storage is natively available in the network development
        // profile. Do not claim that we can disable it or reproduce Android's
        // disabled-by-default setting until a real native policy exists.
        @Override public void setDomStorageEnabled(boolean v) {
            if (destroyed) throw new IllegalStateException("WebView destroyed");
            if (!browser.networkEnabled() || !v) throw unsupported("DOM storage disable/offline mode");
        }
        @Override public boolean getDomStorageEnabled() {
            if (!browser.networkEnabled()) throw unsupported("DOM storage offline mode");
            return true;
        }
        @Override public void setMediaPlaybackRequiresUserGesture(boolean v) { throw unsupported("media gesture"); }
        @Override public void setBlockNetworkImage(boolean v) { if(v)throw unsupported("image policy"); }
        @Override public void setUserAgentString(String v) {
            if (destroyed) throw new IllegalStateException("WebView destroyed");
            if (!browser.networkEnabled()) throw unsupported("user agent");
            // Apply on the serialized operation queue so a subsequent load
            // observes the setting, never a stale native value.
            enqueue("userAgent", () -> {
                String actual = browser.setUserAgent(v);
                if (v != null && !v.isEmpty() && !v.equals(actual))
                    throw new IOException("Native user agent mismatch");
            });
        }
        @Override public String getUserAgentString() {
            if (InlineBrowserSession.inBridgeCall()) throw new IllegalStateException("Synchronous browser query during JavaScript interface call");
            if (destroyed) throw new IllegalStateException("WebView destroyed");
            if (!browser.networkEnabled()) throw unsupported("user agent");
            // Query in queue order, not from a fabricated Android UA string.
            try {
                return operations.submit(browser::userAgent).get(10, TimeUnit.SECONDS);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("User agent query interrupted", failure);
            } catch (ExecutionException | TimeoutException failure) {
                throw new IllegalStateException("Native user agent unavailable", failure);
            }
        }
        @Override public void setAllowFileAccess(boolean v) { if(v)throw unsupported("file access"); }
        @Override public boolean getAllowFileAccess(){return false;}
        @Override public void setAllowContentAccess(boolean v) { if(v)throw unsupported("content access"); }
        @Override public boolean getAllowContentAccess(){return false;}
        @Override public void setAppCacheEnabled(boolean v) { throw unsupported("application cache"); }
        @Override public void setDatabaseEnabled(boolean v) { throw unsupported("database"); }
        @Override public void setLoadsImagesAutomatically(boolean v) { if(!v)throw unsupported("image loading"); }
        @Override public void setUseWideViewPort(boolean v) { throw unsupported("viewport"); }
        @Override public void setLoadWithOverviewMode(boolean v) { throw unsupported("overview"); }
        @Override public void setSupportZoom(boolean v) { throw unsupported("zoom"); }
        @Override public void setBuiltInZoomControls(boolean v) { throw unsupported("zoom controls"); }
        @Override public void setDisplayZoomControls(boolean v) { throw unsupported("zoom display"); }
        @Override public void setCacheMode(int v) {
            if(!browser.networkEnabled()||(v!=LOAD_DEFAULT&&v!=LOAD_NORMAL&&v!=LOAD_NO_CACHE))throw unsupported("cache mode");
            synchronized(InlineWebViewBackend.this){
                enqueue("cacheMode",()->browser.setCacheDisabled(v==LOAD_NO_CACHE));
                cacheMode=v==LOAD_NORMAL?LOAD_DEFAULT:v;
            }
        }
        @Override public int getCacheMode(){return cacheMode;}
        @Override public void setMixedContentMode(int v) { throw unsupported("mixed content"); }
        @Override public void setSupportMultipleWindows(boolean v) { if(v)throw unsupported("multiple windows"); }
        @Override public boolean supportMultipleWindows(){return false;}
        @Override public void setJavaScriptCanOpenWindowsAutomatically(boolean v) { if(v)throw unsupported("popup setting"); }
        @Override public boolean getJavaScriptCanOpenWindowsAutomatically(){return false;}
        @Override public void setDefaultTextEncodingName(String v) { throw unsupported("encoding setting"); }
        @Override public void setStandardFontFamily(String v) { throw unsupported("font setting"); }
        @Override public void setPluginState(PluginState v) { throw unsupported("plugin state"); }
    }
}
