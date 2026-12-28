package android.webkit;

import androidx.appcompat.app.AppCompatActivity;
import java.io.File;
import java.util.Objects;

/**
 * Explicit host provisioning for a desktop worker/fixture. Ordinary contexts
 * never acquire a browser backend; this object grants no privileged Java or
 * native access. A plugin-created context cannot change another context's
 * factory. JVM class visibility is not a security sandbox.
 */
public final class WebViewBackendContext extends AppCompatActivity {
    private final WebViewBackend.Factory factory;

    public WebViewBackendContext(File privateDirectory, WebViewBackend.Factory factory) {
        super(Objects.requireNonNull(privateDirectory));
        this.factory = Objects.requireNonNull(factory);
    }

    WebViewBackend createBackend(WebView owner) {
        return Objects.requireNonNull(factory.create(owner), "WebView backend");
    }
}
