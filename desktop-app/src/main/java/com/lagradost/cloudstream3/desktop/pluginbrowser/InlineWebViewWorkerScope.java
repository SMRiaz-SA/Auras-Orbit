package com.lagradost.cloudstream3.desktop.pluginbrowser;

import android.content.Context;
import android.webkit.WebView;
import android.webkit.WebViewBackendContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.*;

/**
 * Host-provisioned worker ownership. Each view has its own native controller;
 * the configured worker owns a shared persistent browser profile, not a shared player.
 * The caller owns the serial callback executor and must keep it alive until
 * close returns. Only trusted host code supplies the executable directory.
 */
final class InlineWebViewWorkerScope implements AutoCloseable {
    @FunctionalInterface interface SessionFactory {
        InlineBrowserSession open() throws IOException;
    }
    private final SessionFactory sessions;
    private final Executor callbacks;
    private final InlineAndroidWebView.FailureListener failures;
    private final WebViewBackendContext context;
    private final Set<InlineWebViewBackend> active = new HashSet<>();
    private boolean closing;
    private CompletableFuture<Void> closure;
    private final int maxViews;

    InlineWebViewWorkerScope(Path binaries, Path privateWork, Path privateContext,
                             Executor serialCallbacks, InlineAndroidWebView.FailureListener failures) {
        this(() -> new InlineBrowserSession(binaries, privateWork), privateContext, serialCallbacks, failures);
    }

    // Package-local seam for controlled startup/failure fixtures only.
    InlineWebViewWorkerScope(SessionFactory sessions, Path privateContext,
                             Executor serialCallbacks, InlineAndroidWebView.FailureListener failures) {
        this(sessions, privateContext, serialCallbacks, failures, 4);
    }

    InlineWebViewWorkerScope(SessionFactory sessions, Path privateContext,
                             Executor serialCallbacks, InlineAndroidWebView.FailureListener failures, int maxViews) {
        if (maxViews < 0) throw new IllegalArgumentException("Invalid browser budget");
        this.maxViews = maxViews;
        this.sessions = Objects.requireNonNull(sessions);
        this.callbacks = Objects.requireNonNull(serialCallbacks);
        this.failures = Objects.requireNonNull(failures);
        this.context = new WebViewBackendContext(privateContext.toFile(), this::create);
    }

    Context context() { return context; }

    private synchronized InlineWebViewBackend create(WebView owner) {
        if (closing) throw new IllegalStateException("Worker browser scope closed");
        if (maxViews > 0 && active.size() >= maxViews) throw new IllegalStateException("Worker browser session limit reached");
        InlineBrowserSession browser;
        try { browser = sessions.open(); }
        catch (IOException failure) { throw new IllegalStateException("Browser startup failed", failure); }
        InlineWebViewBackend backend;
        try { backend = new InlineWebViewBackend(owner, browser, callbacks, failures); }
        catch (RuntimeException failure) { browser.close(); throw failure; }
        active.add(backend);
        backend.whenClosed().whenComplete((ignored, failure) -> {
            if (failure == null) synchronized (this) { active.remove(backend); }
        });
        return backend;
    }

    @Override public void close() {
        CompletableFuture<Void> result;
        ArrayList<InlineWebViewBackend> snapshot = null;
        synchronized (this) {
            if (!closing) {
                closing = true;
                closure = new CompletableFuture<>();
                snapshot = new ArrayList<>(active);
            }
            result = closure;
        }
        if (snapshot != null) {
            try {
                for (InlineWebViewBackend backend : snapshot) backend.destroy();
                CompletableFuture.allOf(snapshot.stream()
                        .map(b -> b.whenClosed().toCompletableFuture())
                        .toArray(CompletableFuture[]::new))
                        .get(120, TimeUnit.SECONDS);
                result.complete(null);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                result.completeExceptionally(interrupted);
            } catch (Exception failure) {
                result.completeExceptionally(failure);
            }
        }
        result.join();
    }
}
