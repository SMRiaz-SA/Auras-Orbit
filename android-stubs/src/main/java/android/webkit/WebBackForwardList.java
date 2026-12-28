package android.webkit;

@android.annotation.Implemented
public abstract class WebBackForwardList implements Cloneable, java.io.Serializable {
    public abstract WebHistoryItem getCurrentItem();
    public abstract int getCurrentIndex();
    public abstract WebHistoryItem getItemAtIndex(int index);
    public abstract int getSize();
    @Override protected abstract WebBackForwardList clone();
}
