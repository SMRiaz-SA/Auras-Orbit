import com.lagradost.cloudstream3.desktop.pluginbrowser.InlineBrowserSession;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class InlineBrowserSessionProof {
    private static void equal(String expected, String actual) {
        if (!expected.equals(actual)) throw new AssertionError("Expected " + expected + ", got " + actual);
    }
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("orbit-jvm-browser-");
        Path binaries = Path.of(args[0]);
        try {
            try (InlineBrowserSession a = new InlineBrowserSession(binaries, root);
                 InlineBrowserSession b = new InlineBrowserSession(binaries, root)) {
                try { a.evaluate("42"); throw new AssertionError("Expected no-document failure"); }
                catch (IOException expected) { if (!expected.getMessage().contains("NO_DOCUMENT")) throw expected; }
                a.loadHtml("<title>Fixture</title><p id='v'>\u00e9 \u4e16\u754c</p><script>window.answer=42</script>");
                b.loadHtml("<script>window.answer=7</script>");
                equal("42", a.evaluate("window.answer"));
                equal("7", b.evaluate("window.answer"));
                equal("\"null\"", a.evaluate("location.origin"));
                equal("\"\u00e9 \u4e16\u754c\"", a.evaluate("document.getElementById('v').textContent"));
                equal("{\"n\":42,\"ok\":true}", a.evaluate("({n:42,ok:true})"));
                try { a.evaluate("x".repeat(256*1024+1)); throw new AssertionError("Expected limit failure"); }
                catch (IllegalArgumentException expected) {}
                equal("42", a.evaluate("window.answer"));
                a.close();
                try { a.evaluate("1"); throw new AssertionError("Expected closed failure"); }
                catch (IOException expected) {}
                equal("7", b.evaluate("window.answer"));
            }
            // Terminate only the uniquely identified fixture child, not any
            // preexisting Orbit or browser process, and check an independent session.
            try (InlineBrowserSession crashed = new InlineBrowserSession(binaries, root)) {
                crashed.loadHtml("<p>Crash fixture</p>");
                Path realRoot = root.toRealPath();
                var hosts = ProcessHandle.current().descendants()
                    .filter(p -> p.info().command().map(c -> {
                        try { return Path.of(c).toRealPath().startsWith(realRoot); }
                        catch (IOException ignored) { return false; }
                    }).orElse(false))
                    .toList();
                if (hosts.size() != 1) throw new AssertionError("Could not uniquely identify fixture host (found " + hosts.size() + ")");
                var host = hosts.getFirst();
                try (InlineBrowserSession healthy = new InlineBrowserSession(binaries, root)) {
                    healthy.loadHtml("<script>window.answer=99</script>");
                    if (!host.destroyForcibly()) throw new AssertionError("Could not stop fixture host");
                    host.onExit().get(10, java.util.concurrent.TimeUnit.SECONDS);
                    try { crashed.evaluate("1"); throw new AssertionError("Expected dead-process failure"); }
                    catch (IOException expected) {}
                    equal("99", healthy.evaluate("window.answer"));
                }
            }
            try (var files = Files.list(root)) {
                if (files.findAny().isPresent()) throw new AssertionError("Session cleanup incomplete");
            }
            System.out.println("JVM_INLINE_BROWSER_SESSION_PROOF_PASSED");
        } finally { Files.deleteIfExists(root); }
    }
}
