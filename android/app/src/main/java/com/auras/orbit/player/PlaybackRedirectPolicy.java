package com.auras.orbit.player;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/** Restricts media redirects while allowing HTTPS CDNs without forwarding origin credentials. */
final class PlaybackRedirectPolicy {
    enum Decision {
        SAME_ORIGIN,
        CROSS_ORIGIN_STRIP_HEADERS,
        REJECT
    }

    private PlaybackRedirectPolicy() { }

    static Decision decide(String currentUrl, String targetUrl) {
        Origin current = Origin.parse(currentUrl);
        Origin target = Origin.parse(targetUrl);
        if (current == null || target == null) return Decision.REJECT;
        if (current.sameAs(target)) return Decision.SAME_ORIGIN;
        if ("https".equals(current.scheme) && "https".equals(target.scheme)) {
            return Decision.CROSS_ORIGIN_STRIP_HEADERS;
        }
        return Decision.REJECT;
    }

    /** Shared by all data sources created from one factory so a CDN hop stays isolated. */
    static final class ProviderInterceptorGate {
        private final AtomicBoolean disabledAfterCrossOriginRedirect = new AtomicBoolean();

        boolean allows(boolean mayUseSourceHeaders, boolean isSubtitleResource) {
            return !disabledAfterCrossOriginRedirect.get()
                    && (mayUseSourceHeaders || !isSubtitleResource);
        }

        boolean isEnabled() {
            return !disabledAfterCrossOriginRedirect.get();
        }

        boolean admitsProviderInterceptor(boolean requestEligible) {
            return requestEligible && isEnabled();
        }

        boolean mustRejectBeforeNetwork(boolean interceptorWasAdmitted) {
            return interceptorWasAdmitted && !isEnabled();
        }

        void onRedirect(Decision decision) {
            if (decision == Decision.CROSS_ORIGIN_STRIP_HEADERS) {
                disabledAfterCrossOriginRedirect.set(true);
            }
        }
    }

    private static final class Origin {
        final String scheme;
        final String host;
        final int port;

        Origin(String scheme, String host, int port) {
            this.scheme = scheme;
            this.host = host;
            this.port = port;
        }

        static Origin parse(String rawUrl) {
            if (rawUrl == null || rawUrl.isEmpty()) return null;
            try {
                URI uri = new URI(rawUrl);
                String scheme = uri.getScheme();
                String host = uri.getHost();
                if (scheme == null || host == null || host.isEmpty() || uri.getUserInfo() != null) {
                    return null;
                }
                scheme = scheme.toLowerCase(Locale.ROOT);
                if (!"http".equals(scheme) && !"https".equals(scheme)) return null;
                int port = uri.getPort();
                if (port < 0) port = "https".equals(scheme) ? 443 : 80;
                if (port < 1 || port > 65_535) return null;
                return new Origin(scheme, host.toLowerCase(Locale.ROOT), port);
            } catch (URISyntaxException invalidUrl) {
                return null;
            }
        }

        boolean sameAs(Origin other) {
            return other != null && scheme.equals(other.scheme)
                    && host.equals(other.host) && port == other.port;
        }
    }
}
