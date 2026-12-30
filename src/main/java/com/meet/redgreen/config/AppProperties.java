package com.meet.redgreen.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.time.Duration;
import java.util.Locale;
import java.util.regex.Pattern;

@ConfigurationProperties(prefix = "app")
public record AppProperties(
        GitHub github,
        String backendBaseUrl,
        String frontendUrl,
        Boolean cookieSecure,
        String tokenEncryptionKey,
        Session session
) {
    public AppProperties {
        if (github == null) {
            throw new IllegalStateException("app.github configuration is required");
        }
        backendBaseUrl = requireAndStripTrailingSlash(backendBaseUrl, "app.backend-base-url (BACKEND_BASE_URL)");
        frontendUrl = requireAndStripTrailingSlash(frontendUrl, "app.frontend-url (FRONTEND_URL)");
        cookieSecure = cookieSecure == null ? Boolean.TRUE : cookieSecure;
        if (tokenEncryptionKey == null || tokenEncryptionKey.isBlank()) {
            throw new IllegalStateException(
                    "app.token-encryption-key (APP_TOKEN_ENCRYPTION_KEY) must not be blank");
        }
        tokenEncryptionKey = tokenEncryptionKey.trim();
        session = session == null ? new Session(null, null, null) : session;
        // Validate frontendUrl produces a valid origin
        extractOrigin(frontendUrl);
    }

    @Override
    public String toString() {
        return "AppProperties[github=" + github
                + ", backendBaseUrl=" + backendBaseUrl
                + ", frontendUrl=" + frontendUrl
                + ", cookieSecure=" + cookieSecure
                + ", tokenEncryptionKey=[REDACTED]"
                + ", session=" + session + "]";
    }

    public boolean isCookieSecure() {
        return Boolean.TRUE.equals(cookieSecure);
    }

    public String normalizedFrontendOrigin() {
        return extractOrigin(frontendUrl);
    }

    public static String extractOrigin(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(url.trim());
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null) {
                return null;
            }
            String lowerScheme = scheme.toLowerCase(Locale.ROOT);
            String lowerHost = host.toLowerCase(Locale.ROOT);
            int port = uri.getPort();
            boolean isDefaultPort = port == -1
                    || ("http".equals(lowerScheme) && port == 80)
                    || ("https".equals(lowerScheme) && port == 443);
            return isDefaultPort
                    ? lowerScheme + "://" + lowerHost
                    : lowerScheme + "://" + lowerHost + ":" + port;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String requireAndStripTrailingSlash(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " must not be blank");
        }
        String trimmed = value.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    public record GitHub(
            long appId,
            String clientId,
            String clientSecret,
            String webhookSecret,
            String privateKeyPath,
            String privateKeyBase64,
            String apiBaseUrl,
            String oauthBaseUrl,
            String appSlug
    ) {
        private static final Pattern APP_SLUG_PATTERN = Pattern.compile("^[a-zA-Z0-9-]+$");

        public GitHub {
            if (appId <= 0) {
                throw new IllegalStateException("app.github.app-id (GITHUB_APP_ID) must be > 0");
            }
            clientId = requireNonBlank(clientId, "app.github.client-id (GITHUB_CLIENT_ID)");
            clientSecret = requireNonBlank(clientSecret, "app.github.client-secret (GITHUB_CLIENT_SECRET)");
            webhookSecret = requireNonBlank(webhookSecret, "app.github.webhook-secret (GITHUB_WEBHOOK_SECRET)");
            boolean hasPath = privateKeyPath != null && !privateKeyPath.isBlank();
            boolean hasBase64 = privateKeyBase64 != null && !privateKeyBase64.isBlank();
            if (!hasPath && !hasBase64) {
                throw new IllegalStateException(
                        "One of app.github.private-key-path (GITHUB_APP_PRIVATE_KEY_PATH) or "
                                + "app.github.private-key-base64 (GITHUB_APP_PRIVATE_KEY_BASE64) is required");
            }
            privateKeyPath = hasPath ? privateKeyPath.trim() : null;
            privateKeyBase64 = hasBase64 ? privateKeyBase64.trim() : null;
            apiBaseUrl = (apiBaseUrl == null || apiBaseUrl.isBlank())
                    ? "https://api.github.com"
                    : requireAndStripTrailingSlash(apiBaseUrl, "app.github.api-base-url");
            oauthBaseUrl = (oauthBaseUrl == null || oauthBaseUrl.isBlank())
                    ? "https://github.com"
                    : requireAndStripTrailingSlash(oauthBaseUrl, "app.github.oauth-base-url");
            if (appSlug == null || appSlug.isBlank()) {
                appSlug = null;
            } else {
                appSlug = appSlug.trim();
                if (!APP_SLUG_PATTERN.matcher(appSlug).matches()) {
                    throw new IllegalStateException(
                            "app.github.app-slug (GITHUB_APP_SLUG) may only contain letters, digits, and hyphens");
                }
            }
        }

        @Override
        public String toString() {
            return "GitHub[appId=" + appId
                    + ", appSlug=" + appSlug
                    + ", clientId=" + clientId
                    + ", clientSecret=[REDACTED]"
                    + ", webhookSecret=[REDACTED]"
                    + ", privateKeyPath=" + privateKeyPath
                    + ", privateKeyBase64=" + (privateKeyBase64 == null ? "null" : "[REDACTED]")
                    + ", apiBaseUrl=" + apiBaseUrl
                    + ", oauthBaseUrl=" + oauthBaseUrl + "]";
        }

        private static String requireNonBlank(String value, String name) {
            if (value == null || value.isBlank()) {
                throw new IllegalStateException(name + " must not be blank");
            }
            return value.trim();
        }
    }

    public record Session(
            Duration ttl,
            Duration slidingThreshold,
            Duration maxAge
    ) {
        public Session {
            ttl = ttl == null ? Duration.ofDays(30) : ttl;
            slidingThreshold = slidingThreshold == null ? Duration.ofDays(15) : slidingThreshold;
            maxAge = maxAge == null ? Duration.ofDays(90) : maxAge;
            if (ttl.isZero() || ttl.isNegative()) {
                throw new IllegalStateException("app.session.ttl must be positive");
            }
            if (slidingThreshold.isNegative() || slidingThreshold.compareTo(ttl) >= 0) {
                throw new IllegalStateException("app.session.sliding-threshold must be non-negative and < ttl");
            }
            if (maxAge.compareTo(ttl) < 0) {
                throw new IllegalStateException("app.session.max-age must be >= ttl");
            }
        }
    }
}
