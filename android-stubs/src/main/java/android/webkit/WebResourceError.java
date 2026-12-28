package android.webkit;

@android.annotation.Implemented
public abstract class WebResourceError {
    public abstract int getErrorCode();
    public abstract CharSequence getDescription();
}
