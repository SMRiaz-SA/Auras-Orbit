package com.lagradost.cloudstream3.desktop.pluginbrowser;

import android.content.Context;
import android.graphics.Bitmap;
import android.webkit.*;
import java.nio.file.*;
import java.util.Comparator;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

public final class OrdinaryWebViewProof {
    private static void equal(Object expected, Object actual) {
        if (!Objects.equals(expected, actual))
            throw new AssertionError("Expected " + expected + ", got " + actual);
    }
    private static void rejects(Class<? extends Throwable> type, Runnable action) {
        try { action.run(); } catch (Throwable failure) {
            if (type.isInstance(failure)) return;
            throw new AssertionError("Wrong failure", failure);
        }
        throw new AssertionError("Expected " + type.getSimpleName());
    }
    private static <T> T next(BlockingQueue<T> events) throws InterruptedException {
        T value = events.poll(45, TimeUnit.SECONDS);
        if (value == null) throw new AssertionError("Callback deadline");
        return value;
    }
    private static WebViewClient client(WebView expected, BlockingQueue<String> events) {
        return new WebViewClient() {
            @Override public void onPageStarted(WebView view, String url, Bitmap icon) {
                equal(expected, view);
                events.add("start:" + url + ":" + Thread.currentThread().getName());
            }
            @Override public void onPageFinished(WebView view, String url) {
                equal(expected, view);
                events.add("finish:" + url + ":" + Thread.currentThread().getName());
            }
        };
    }
    private static void empty(Path directory) throws Exception {
        try (var files = Files.list(directory)) {
            if (files.findAny().isPresent()) throw new AssertionError("Browser profile not cleaned");
        }
    }
    private static void legacy(Context context) {
        var old = WebView.loadUrlHandler;
        try {
            WebView view = new WebView(context);
            AtomicInteger calls = new AtomicInteger();
            WebView.loadUrlHandler = (v, url) -> {
                equal(view, v); equal("legacy:fixture", url); calls.incrementAndGet();
            };
            view.loadUrl("legacy:fixture");
            equal(1, calls.get());
            WebViewClient client = new WebViewClient();
            view.setWebViewClient(client);
            equal(client, view.getWebViewClient());
            if (view.getSettings() == view.getSettings()) throw new AssertionError("Legacy settings changed");
            view.getSettings().setJavaScriptEnabled(true);
            equal(false, view.getSettings().getJavaScriptEnabled());
            view.evaluateJavascript("fixture", result -> { equal(null, result); calls.incrementAndGet(); });
            equal(2, calls.get());
            view.addJavascriptInterface(new Object(), "legacy");
            view.reload(); view.stopLoading(); view.destroy();
            rejects(UnsupportedOperationException.class,
                    () -> view.loadDataWithBaseURL(null, "", null, null, null));
        } finally { WebView.loadUrlHandler = old; }
    }
    public static void main(String[] args) throws Exception {
        // Verify descriptor using the ordinary Android class, not an adapter subclass.
        equal(void.class, WebView.class.getMethod("loadDataWithBaseURL", String.class,
                String.class, String.class, String.class, String.class).getReturnType());
        Path root = Files.createTempDirectory("orbit-ordinary-webview-proof-");
        Path workA = Files.createDirectory(root.resolve("a"));
        Path workB = Files.createDirectory(root.resolve("b"));
        Path binaries = Path.of(args[0]);
        ExecutorService callbacksA = Executors.newSingleThreadExecutor(r -> new Thread(r, "worker-a"));
        ExecutorService callbacksB = Executors.newSingleThreadExecutor(r -> new Thread(r, "worker-b"));
        BlockingQueue<String> a = new LinkedBlockingQueue<>(), b = new LinkedBlockingQueue<>();
        var old = WebView.loadUrlHandler;
        try {
            legacy(new Context(root.resolve("legacy").toFile()));
            WebView.loadUrlHandler = (v, url) -> { throw new AssertionError("Backed view fell through to legacy"); };
            try (var ownerA = new InlineWebViewWorkerScope(binaries, workA, root.resolve("context-a"),
                        callbacksA, (op, error) -> a.add("error:" + op + ":" + Thread.currentThread().getName()));
                 var ownerB = new InlineWebViewWorkerScope(binaries, workB, root.resolve("context-b"),
                        callbacksB, (op, error) -> b.add("error:" + op + ":" + Thread.currentThread().getName()))) {
                WebView va = new WebView(ownerA.context()), vb = new WebView(ownerB.context());
                equal(WebView.class, va.getClass()); equal(ownerA.context(), va.getContext());
                equal(va.getSettings(), va.getSettings());
                equal(false, va.getSettings().getJavaScriptEnabled());
                va.setWebViewClient(client(va, a)); vb.setWebViewClient(client(vb, b));
                va.getSettings().setJavaScriptEnabled(true);
                BlockingQueue<String> chrome = new LinkedBlockingQueue<>();
                WebChromeClient chromeClient = new WebChromeClient() {
                    @Override public void onProgressChanged(WebView view, int progress) {
                        equal(va, view); equal("worker-a", Thread.currentThread().getName());
                        chrome.add("progress:" + progress);
                    }
                    @Override public void onReceivedTitle(WebView view, String title) {
                        equal(va, view); equal("worker-a", Thread.currentThread().getName());
                        chrome.add("title:" + title);
                    }
                };
                va.setWebChromeClient(chromeClient);
                equal(chromeClient, va.getWebChromeClient());
                String html = "<title>Before</title><script>document.title='After';window.answer=42</script>";
                va.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null);
                vb.loadDataWithBaseURL("about:blank", html, null, null, "about:blank");
                va.evaluateJavascript("window.answer", value -> a.add("value:" + value));
                equal("start:about:blank:worker-a", next(a)); equal("finish:about:blank:worker-a", next(a));
                equal("value:42", next(a)); equal("After", va.getTitle());
                equal("progress:0", next(chrome)); equal("title:After", next(chrome));
                equal("progress:100", next(chrome));
                va.evaluateJavascript("document.title='Dynamic';true", value -> a.add("value:" + value));
                equal("value:true", next(a)); equal("title:Dynamic", next(chrome));
                equal("Dynamic", va.getTitle());
                va.setWebChromeClient(null); equal(null, va.getWebChromeClient());
                va.evaluateJavascript("document.title='Unobserved';true", value -> a.add("value:" + value));
                equal("value:true", next(a));
                if (chrome.poll(300, TimeUnit.MILLISECONDS) != null) throw new AssertionError("Detached chrome callback");
                equal("start:about:blank:worker-b", next(b)); equal("finish:about:blank:worker-b", next(b));
                equal("Before", vb.getTitle()); equal(false, vb.getSettings().getJavaScriptEnabled());
                vb.evaluateJavascript("42", value -> b.add("unexpected-success"));
                equal("error:evaluate:worker-b", next(b));
                rejects(UnsupportedOperationException.class, () -> va.loadDataWithBaseURL("https://fixture.invalid", html, null, null, null));
                rejects(UnsupportedOperationException.class, () -> va.loadDataWithBaseURL(null, html, "text/plain", null, null));
                rejects(UnsupportedOperationException.class, () -> va.loadDataWithBaseURL(null, html, null, "base64", null));
                rejects(IllegalArgumentException.class, () -> va.loadDataWithBaseURL(null, html, null, null, "relative-history"));
                rejects(UnsupportedOperationException.class, () -> va.addJavascriptInterface(new Object(), "fixture"));
                rejects(UnsupportedOperationException.class, () -> va.getSettings().setAllowFileAccess(true));
                rejects(UnsupportedOperationException.class, () -> va.loadUrl("https://fixture.invalid"));
                va.reload();
                equal("start:about:blank:worker-a",next(a));equal("finish:about:blank:worker-a",next(a));
                equal("After",va.getTitle());
                equal(1,va.copyBackForwardList().getSize());
                va.loadDataWithBaseURL(null,"<title>Other opaque</title><script>window.answer=7</script>",null,null,"https://fixture.invalid/history");
                equal("start:https://fixture.invalid/history:worker-a",next(a));equal("finish:https://fixture.invalid/history:worker-a",next(a));
                equal("https://fixture.invalid/history",va.copyBackForwardList().getCurrentItem().getUrl());
                va.evaluateJavascript("[window.answer,window.origin]",v->a.add("value:"+v));
                equal("value:[7,\"null\"]",next(a));
                equal(true,va.canGoBack());
                va.goBack();
                equal("start:about:blank:worker-a",next(a));equal("finish:about:blank:worker-a",next(a));
                va.evaluateJavascript("window.answer",v->a.add("value:"+v));
                equal("value:42",next(a));
                va.goForward();
                equal("start:https://fixture.invalid/history:worker-a",next(a));equal("finish:https://fixture.invalid/history:worker-a",next(a));
                va.clearHistory();equal(1,va.copyBackForwardList().getSize());equal(false,va.canGoBack());
                String large="<title>Large</title><body>"+"x".repeat(210000)+"</body>";
                va.loadDataWithBaseURL(null,large,null,null,null);
                equal("start:about:blank:worker-a",next(a));equal("finish:about:blank:worker-a",next(a));
                equal(2,va.copyBackForwardList().getSize());equal("Large",va.copyBackForwardList().getCurrentItem().getTitle());
                va.goBack();equal("start:https://fixture.invalid/history:worker-a",next(a));equal("finish:https://fixture.invalid/history:worker-a",next(a));
                va.goForward();equal("start:about:blank:worker-a",next(a));equal("finish:about:blank:worker-a",next(a));
                equal("Large",va.getTitle());
                System.out.println("PAGED_OPAQUE_HISTORY_PASSED");
                va.stopLoading(); // No active navigation: no-op, not a fatal command.
                ownerA.close();
                empty(workA);
                rejects(IllegalStateException.class, () -> new WebView(ownerA.context()));
                rejects(IllegalStateException.class, () -> va.evaluateJavascript("42", null));
                vb.getSettings().setJavaScriptEnabled(true);
                vb.loadUrl("about:blank");
                vb.evaluateJavascript("1+2", value -> b.add("value:" + value));
                equal("start:about:blank:worker-b", next(b)); equal("finish:about:blank:worker-b", next(b));
                equal("value:3", next(b));
                vb.destroy(); vb.destroy();
                rejects(IllegalStateException.class, () -> vb.getSettings().setJavaScriptEnabled(false));
                ownerB.close(); empty(workB);
            }
            BlockingQueue<Runnable> pending = new LinkedBlockingQueue<>();
            AtomicInteger delivered = new AtomicInteger();
            try (var owner = new InlineWebViewWorkerScope(binaries, workA, root.resolve("deferred"),
                        pending::add, (op, error) -> delivered.incrementAndGet())) {
                WebView v = new WebView(owner.context());
                v.setWebViewClient(new WebViewClient() {
                    @Override public void onPageStarted(WebView view, String url, Bitmap icon) { delivered.incrementAndGet(); }
                    @Override public void onPageFinished(WebView view, String url) { delivered.incrementAndGet(); }
                });
                v.loadDataWithBaseURL(null, "<title>Deferred</title>", null, null, null);
                Runnable start = next(pending), finish = next(pending);
                owner.close(); start.run(); finish.run(); equal(0, delivered.get());
                empty(workA);
            }
            try (var owner = new InlineWebViewWorkerScope(() -> {
                        InlineBrowserSession dead = new InlineBrowserSession(binaries, workA);
                        dead.close(); return dead;
                    }, root.resolve("failure"), callbacksA,
                    (op, error) -> a.add("error:" + op))) {
                WebView v = new WebView(owner.context());
                v.setWebViewClient(client(v, a));
                v.loadDataWithBaseURL(null, "<title>Failure</title>", null, null, null);
                equal("start:about:blank:worker-a", next(a)); equal("error:load", next(a));
                equal(null, v.getTitle()); equal(null, v.getUrl());
            }
            empty(workA);
            try (var owner = new InlineWebViewWorkerScope(root.resolve("missing"), workA,
                        root.resolve("startup-failure"), callbacksA, (op, error) -> {})) {
                rejects(IllegalStateException.class, () -> new WebView(owner.context()));
                empty(workA);
            }
            if (!a.isEmpty() || !b.isEmpty()) throw new AssertionError("Unexpected callbacks");
            legacy(new Context(root.resolve("legacy-again").toFile()));
            System.out.println("ORDINARY_WEBVIEW_ABI_PROOF_PASSED");
        } finally {
            WebView.loadUrlHandler = old;
            callbacksA.shutdownNow(); callbacksB.shutdownNow();
            try (var paths = Files.walk(root)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            }
        }
    }
}
