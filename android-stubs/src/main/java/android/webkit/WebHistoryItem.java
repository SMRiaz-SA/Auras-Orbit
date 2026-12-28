package android.webkit;

import android.graphics.Bitmap;

@android.annotation.Implemented
public abstract class WebHistoryItem implements Cloneable {
    @Deprecated public abstract int getId();
    public abstract String getUrl();
    public abstract String getOriginalUrl();
    public abstract String getTitle();
    public abstract Bitmap getFavicon();
    @Override protected abstract WebHistoryItem clone();
}
