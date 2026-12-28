package com.auras.orbit.stremio;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.TimeUnit;

import okhttp3.ConnectionPool;
import okhttp3.Dns;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Explicit redirect policy for catalogue JSON only. Each connection uses the addresses validated for its hop. */
final class CatalogHttpTransport {
    private static final int MAX_REDIRECTS = 5;
    // System DNS may block after cancellation. Keep its concurrency and queue bounded.
    private static final ThreadPoolExecutor DNS_WORKERS = new ThreadPoolExecutor(
            2, 2, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(8), task -> {
                Thread thread = new Thread(task, "catalogue-dns");
                thread.setDaemon(true);
                return thread;
            });

    interface Resolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private final Resolver resolver;
    private final long timeoutMillis;

    CatalogHttpTransport() {
        this(InetAddress::getAllByName);
    }

    CatalogHttpTransport(Resolver resolver) {
        this(resolver, StremioAddonClient.CALL_TIMEOUT_MS);
    }

    CatalogHttpTransport(Resolver resolver, long timeoutMillis) {
        this.resolver = resolver;
        this.timeoutMillis = timeoutMillis;
    }

    Response execute(OkHttpClient base, URI initial) throws IOException {
        URI current = initial;
        boolean fixture = isFixtureHost(initial.getHost());
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        Set<String> visited = new HashSet<>();
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            validateTarget(current, fixture);
            String key = current.normalize().toASCIIString();
            if (!visited.add(key)) throw rejected();
            String host = current.getHost();
            if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
            InetAddress[] addresses = resolveWithinDeadline(host, deadline);
            if (addresses.length == 0) throw rejected();
            for (InetAddress address : addresses) {
                if (fixture ? !address.isLoopbackAddress() : !isPublicAddress(address)) throw rejected();
            }
            final String pinnedHost = host;
            final List<InetAddress> pinned = Arrays.asList(addresses.clone());
            Dns dns = name -> {
                if (!name.equalsIgnoreCase(pinnedHost)) throw new UnknownHostException("Unexpected catalogue host");
                return pinned;
            };
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw rejected();
            OkHttpClient client = base.newBuilder()
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .proxy(Proxy.NO_PROXY)
                    .connectionPool(new ConnectionPool(0, 1, TimeUnit.SECONDS))
                    .dns(dns)
                    .callTimeout(remaining, TimeUnit.NANOSECONDS)
                    .build();
            Request request = new Request.Builder().url(current.toASCIIString()).get()
                    .header("Accept", "application/json")
                    .header("User-Agent", "AurasOrbit/1.0").build();
            Response response = client.newCall(request).execute();
            int code = response.code();
            if (code != 301 && code != 302 && code != 303 && code != 307 && code != 308) return response;
            try (Response ignored = response) {
                List<String> locations = response.headers("Location");
                if (hop == MAX_REDIRECTS || locations.size() != 1) throw rejected();
                String location = locations.get(0);
                if (location.isEmpty() || location.length() > StremioAddonClient.MAX_MANIFEST_URL_CHARS) throw rejected();
                URI next;
                try {
                    next = current.resolve(new URI(location)).normalize();
                } catch (IllegalArgumentException | URISyntaxException error) {
                    throw rejected();
                }
                if (fixture && !sameOrigin(initial, next)) throw rejected();
                current = next;
            }
        }
        throw rejected();
    }

    private InetAddress[] resolveWithinDeadline(String host, long deadline) throws IOException {
        Future<InetAddress[]> future;
        try {
            future = DNS_WORKERS.submit(() -> resolver.resolve(host));
        } catch (RejectedExecutionException error) {
            throw rejected();
        }
        try {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw new TimeoutException();
            return future.get(remaining, TimeUnit.NANOSECONDS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw rejected();
        } catch (ExecutionException | TimeoutException error) {
            throw rejected();
        } finally {
            if (!future.isDone()) {
                future.cancel(true);
                DNS_WORKERS.purge();
            }
        }
    }

    static void validateTarget(URI uri, boolean fixture) throws IOException {
        if (uri == null || uri.getHost() == null || uri.getRawUserInfo() != null
                || uri.getRawFragment() != null || uri.toASCIIString().length() > StremioAddonClient.MAX_MANIFEST_URL_CHARS
                || uri.getPort() == 0 || uri.getPort() > 65535) throw rejected();
        String scheme = uri.getScheme();
        if (fixture) {
            if (!isFixtureHost(uri.getHost()) || !("http".equalsIgnoreCase(scheme)
                    || "https".equalsIgnoreCase(scheme))) throw rejected();
        } else if (!"https".equalsIgnoreCase(scheme) || isFixtureHost(uri.getHost())) {
            throw rejected();
        }
    }

    private static boolean isFixtureHost(String host) {
        if (host == null) return false;
        String h = host.toLowerCase(Locale.ROOT);
        return h.equals("localhost") || h.equals("127.0.0.1") || h.equals("[::1]") || h.equals("::1");
    }

    private static boolean sameOrigin(URI a, URI b) {
        return b.getHost() != null && a.getHost().equalsIgnoreCase(b.getHost())
                && a.getScheme().equalsIgnoreCase(b.getScheme()) && effectivePort(a) == effectivePort(b);
    }

    private static int effectivePort(URI uri) {
        return uri.getPort() >= 0 ? uri.getPort() : "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    static boolean isPublicAddress(InetAddress address) {
        byte[] b = address.getAddress();
        if (b.length == 4) {
            int a = b[0] & 255, c = b[1] & 255, d = b[2] & 255;
            return a != 0 && a != 10 && a != 127 && a < 224
                    && !(a == 100 && c >= 64 && c <= 127)
                    && !(a == 169 && c == 254) && !(a == 172 && c >= 16 && c <= 31)
                    && !(a == 192 && (c == 168 || c == 0 || c == 2 || c == 88 && d == 99))
                    && !(a == 198 && (c == 18 || c == 19 || c == 51 && d == 100))
                    && !(a == 203 && c == 0 && d == 113);
        }
        if (b.length != 16) return false;
        // Accept global unicast only, excluding special-purpose and transition prefixes.
        int a = b[0] & 255, c = b[1] & 255, d = b[2] & 255, e = b[3] & 255;
        return (a & 0xe0) == 0x20 && !(a == 0x20 && c == 0x01 && (d < 2 || d == 0x0d && e == 0xb8))
                && !(a == 0x20 && c == 0x02);
    }

    private static IOException rejected() {
        return new IOException("The Stremio catalogue redirect or destination is not permitted.");
    }
}
