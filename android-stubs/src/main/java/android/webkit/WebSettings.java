package android.webkit;

@android.annotation.Stub
public class WebSettings {
    public static final int LOAD_DEFAULT = -1;
    @Deprecated public static final int LOAD_NORMAL = 0;
    public static final int LOAD_CACHE_ELSE_NETWORK = 1;
    public static final int LOAD_NO_CACHE = 2;
    public static final int LOAD_CACHE_ONLY = 3;
    public void setJavaScriptEnabled(boolean flag) {}
    public boolean getJavaScriptEnabled() { return false; }
    public void setDomStorageEnabled(boolean flag) {}
    public boolean getDomStorageEnabled() { return false; }
    public void setMediaPlaybackRequiresUserGesture(boolean flag) {}
    public void setBlockNetworkImage(boolean flag) {}
    public boolean getBlockNetworkImage() { return false; }
    public boolean getLoadsImagesAutomatically() { return true; }
    public void setUserAgentString(String ua) {}
    public String getUserAgentString() { return null; }
    public void setAllowFileAccess(boolean flag) {}
    public boolean getAllowFileAccess() { return false; }
    public void setAllowContentAccess(boolean flag) {}
    public boolean getAllowContentAccess() { return false; }
    public void setAppCacheEnabled(boolean flag) {}
    public void setDatabaseEnabled(boolean flag) {}
    public void setLoadsImagesAutomatically(boolean flag) {}
    public void setUseWideViewPort(boolean flag) {}
    public void setLoadWithOverviewMode(boolean flag) {}
    public void setSupportZoom(boolean flag) {}
    public void setBuiltInZoomControls(boolean flag) {}
    public void setDisplayZoomControls(boolean flag) {}
    public void setCacheMode(int mode) {}
    public int getCacheMode() { return LOAD_DEFAULT; }
    public void setMixedContentMode(int mode) {}
    public void setSupportMultipleWindows(boolean flag) {}
    public boolean supportMultipleWindows() { return false; }
    public void setJavaScriptCanOpenWindowsAutomatically(boolean flag) {}
    public boolean getJavaScriptCanOpenWindowsAutomatically() { return false; }
    public void setDefaultTextEncodingName(String name) {}
    public void setStandardFontFamily(String font) {}
    public void setPluginState(PluginState state) {}
    
    public enum PluginState {
        ON, ON_DEMAND, OFF
    }
}
