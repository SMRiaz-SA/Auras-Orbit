package com.lagradost.cloudstream3.desktop.pluginbrowser;

import android.content.Context;
import android.webkit.WebView;
import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;

/** Explicit experimental adapter retained for the RT004 controlled fixture. */
public final class InlineAndroidWebView extends WebView {
    @FunctionalInterface public interface FailureListener {
        void failed(String operation, IOException failure);
    }

    public InlineAndroidWebView(Context context, InlineBrowserSession browser,
                                Executor serialCallbackExecutor, FailureListener failureListener) {
        super(Objects.requireNonNull(context), owner -> new InlineWebViewBackend(
                owner, browser, serialCallbackExecutor, failureListener));
    }

    public CompletionStage<Void> whenClosed() {
        return ((InlineWebViewBackend) desktopBackend()).whenClosed();
    }
}
