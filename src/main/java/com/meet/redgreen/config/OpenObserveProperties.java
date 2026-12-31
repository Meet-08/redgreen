package com.meet.redgreen.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.regex.Pattern;

@ConfigurationProperties(prefix = "app.openobserve")
public record OpenObserveProperties(
        String baseUrl,
        String org,
        String searchUser,
        String searchPassword,
        String proxySharedSecret,
        Duration resolveCacheTtl
) {
    private static final Pattern ORG_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]+$");

    public OpenObserveProperties {
        baseUrl = requireAndStripTrailingSlash(baseUrl, "app.openobserve.base-url (OPENOBSERVE_BASE_URL)");
        org = (org == null || org.isBlank()) ? "default" : org.trim();
        if (!ORG_PATTERN.matcher(org).matches()) {
            throw new IllegalStateException(
                    "app.openobserve.org (OPENOBSERVE_ORG) may only contain letters, digits, underscores, and hyphens");
        }
        searchUser = requireNonBlank(searchUser, "app.openobserve.search-user (OPENOBSERVE_SEARCH_USER)");
        searchPassword = requireNonBlank(searchPassword, "app.openobserve.search-password (OPENOBSERVE_SEARCH_PASSWORD)");
        proxySharedSecret = requireNonBlank(
                proxySharedSecret, "app.openobserve.proxy-shared-secret (OTLP_PROXY_SHARED_SECRET)");
        resolveCacheTtl = resolveCacheTtl == null ? Duration.ofSeconds(45) : resolveCacheTtl;
        if (resolveCacheTtl.isZero() || resolveCacheTtl.isNegative()) {
            throw new IllegalStateException("app.openobserve.resolve-cache-ttl must be positive");
        }
    }

    @Override
    public String toString() {
        return "OpenObserveProperties[baseUrl=" + baseUrl
                + ", org=" + org
                + ", searchUser=" + searchUser
                + ", searchPassword=[REDACTED]"
                + ", proxySharedSecret=[REDACTED]"
                + ", resolveCacheTtl=" + resolveCacheTtl + "]";
    }

    private static String requireNonBlank(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " must not be blank");
        }
        return value.trim();
    }

    private static String requireAndStripTrailingSlash(String value, String name) {
        String trimmed = requireNonBlank(value, name);
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}
