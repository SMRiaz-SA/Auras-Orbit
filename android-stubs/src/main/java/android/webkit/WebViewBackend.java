package android.webkit;

/**
 * Desktop host SPI, not an Android API or a security boundary. A factory is
 * associated with one explicitly provisioned Context, never a global switch.
 * Factories must not call back into the view during its construction.
 */
public interface WebViewBackend {
    @FunctionalInterface interface Factory {
        WebViewBackend create(WebView owner);
    }
    WebSettings getSettings();
    String getTitle();
    String getUrl();
    void loadDataWithBaseURL(String baseUrl, String data, String mimeType, String encoding, String historyUrl);
    void loadUrl(String url);
    default void loadUrl(String url, java.util.Map<String,String> headers) {
        if (!headers.isEmpty()) throw new UnsupportedOperationException("Additional headers");
        loadUrl(url);
    }
    void setWebViewClient(WebViewClient client);
    WebViewClient getWebViewClient();
    void setWebChromeClient(WebChromeClient client);
    default WebChromeClient getWebChromeClient() { return null; }
    void addJavascriptInterface(Object object, String name);
    default void removeJavascriptInterface(String name) { throw new UnsupportedOperationException("JavaScript interface removal"); }
    void evaluateJavascript(String script, ValueCallback<String> callback);
    default void postUrl(String url,byte[] data) { throw new UnsupportedOperationException("POST navigation"); }
    default boolean canGoBack() { return false; }
    default boolean canGoForward() { return false; }
    default void goBack() { throw new UnsupportedOperationException("Back navigation"); }
    default void goForward() { throw new UnsupportedOperationException("Forward navigation"); }
    default boolean canGoBackOrForward(int steps) { throw new UnsupportedOperationException("Indexed history query"); }
    default void goBackOrForward(int steps) { throw new UnsupportedOperationException("Indexed history navigation"); }
    default WebBackForwardList copyBackForwardList() { throw new UnsupportedOperationException("History snapshot"); }
    default void clearHistory() { throw new UnsupportedOperationException("History clear"); }
    default String getOriginalUrl() { return getUrl(); }
    default void clearCache(boolean includeDiskFiles) { throw new UnsupportedOperationException("Cache clearing"); }
    void stopLoading();
    void reload();
    void destroy();
}
