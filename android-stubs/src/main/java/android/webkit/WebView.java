package android.webkit;

import android.content.Context;
import android.view.View;

@android.annotation.Stub
public class WebView extends View {
    public static java.util.function.BiConsumer<WebView, String> loadUrlHandler = null;
    private WebViewClient webViewClient = null;
    private WebChromeClient webChromeClient;
    private final Context context;
    private final WebViewBackend backend;

    public WebView(Context context) {
        this(context, context instanceof WebViewBackendContext scoped ? scoped::createBackend : null);
    }

    /** Explicit subclass/host constructor, bypasses context auto-provisioning. */
    protected WebView(Context context, WebViewBackend.Factory factory) {
        this.context = context;
        this.backend = factory == null ? null : java.util.Objects.requireNonNull(factory.create(this));
    }

    protected final WebViewBackend desktopBackend() { return backend; }

    public Context getContext() { return context; }
    public WebSettings getSettings() { return backend == null ? new WebSettings() : backend.getSettings(); }
    public String getTitle() { return backend == null ? null : backend.getTitle(); }
    public String getUrl() { return backend == null ? null : backend.getUrl(); }

    public void loadDataWithBaseURL(String baseUrl, String data, String mimeType, String encoding, String historyUrl) {
        if (backend == null) throw new UnsupportedOperationException("Inline WebView backend not provisioned");
        backend.loadDataWithBaseURL(baseUrl, data, mimeType, encoding, historyUrl);
    }

    public void loadUrl(String url) {
        if (backend != null) backend.loadUrl(url);
        else if (loadUrlHandler != null) loadUrlHandler.accept(this, url);
    }

    public void loadUrl(String url, java.util.Map<String,String> additionalHttpHeaders) {
        if (backend != null) backend.loadUrl(url,additionalHttpHeaders);
        else loadUrl(url);
    }

    public void setWebViewClient(WebViewClient client) {
        if (backend != null) backend.setWebViewClient(client);
        else webViewClient = client;
    }

    public WebViewClient getWebViewClient() {
        return backend == null ? webViewClient : backend.getWebViewClient();
    }

    public void setWebChromeClient(WebChromeClient client) {
        if (backend != null) backend.setWebChromeClient(client);
        else webChromeClient = client;
    }

    public WebChromeClient getWebChromeClient() {
        return backend == null ? webChromeClient : backend.getWebChromeClient();
    }

    public void addJavascriptInterface(Object obj, String interfaceName) {
        if (backend != null) backend.addJavascriptInterface(obj, interfaceName);
    }

    public void removeJavascriptInterface(String name) {
        if (backend != null) backend.removeJavascriptInterface(name);
    }

    public void evaluateJavascript(String script, ValueCallback<String> resultCallback) {
        if (backend != null) backend.evaluateJavascript(script, resultCallback);
        else if (resultCallback != null) resultCallback.onReceiveValue(null);
    }

    public void postUrl(String url,byte[] postData) {
        if(backend==null)throw new UnsupportedOperationException("POST backend not provisioned");
        backend.postUrl(url,postData);
    }
    public boolean canGoBack() { return backend!=null&&backend.canGoBack(); }
    public boolean canGoForward() { return backend!=null&&backend.canGoForward(); }
    public void goBack() { if(backend!=null)backend.goBack(); }
    public void goForward() { if(backend!=null)backend.goForward(); }
    public boolean canGoBackOrForward(int steps) { return backend!=null&&backend.canGoBackOrForward(steps); }
    public void goBackOrForward(int steps) { if(backend!=null)backend.goBackOrForward(steps); }
    public WebBackForwardList copyBackForwardList() {
        if(backend==null)throw new UnsupportedOperationException("History backend not provisioned");
        return backend.copyBackForwardList();
    }
    public void clearHistory() { if(backend!=null)backend.clearHistory(); }
    public String getOriginalUrl() { return backend==null?null:backend.getOriginalUrl(); }

    public void clearCache(boolean includeDiskFiles) {
        if(backend==null)throw new UnsupportedOperationException("Cache backend not provisioned");
        backend.clearCache(includeDiskFiles);
    }
    public void stopLoading() { if (backend != null) backend.stopLoading(); }
    public void reload() { if (backend != null) backend.reload(); }
    public void destroy() { if (backend != null) backend.destroy(); }
}
