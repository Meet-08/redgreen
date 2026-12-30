package com.meet.redgreen.util;

import com.meet.redgreen.features.auth.AuthDtos.OAuthContext;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseCookie;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class CookieUtilsTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void encodeAndDecodeOAuthContextRoundTrips() {
        OAuthContext original = new OAuthContext("state-123", "verifier-456", 99L);
        String encoded = CookieUtils.encodeOAuthContext(original, objectMapper);
        assertThat(encoded).doesNotContain("=");

        assertThat(CookieUtils.decodeOAuthContext(encoded, objectMapper))
                .isPresent()
                .contains(original);
    }

    @Test
    void decodeOAuthContextReturnsEmptyOnMalformedOrIncompleteInput() {
        assertThat(CookieUtils.decodeOAuthContext(null, objectMapper)).isEmpty();
        assertThat(CookieUtils.decodeOAuthContext("", objectMapper)).isEmpty();
        assertThat(CookieUtils.decodeOAuthContext("!!!not-base64!!!", objectMapper)).isEmpty();
        assertThat(CookieUtils.decodeOAuthContext("e30", objectMapper)).isEmpty(); // {}
    }

    @Test
    void buildAndClearCookieSetExpectedSecurityAttributes() {
        ResponseCookie cookie = CookieUtils.buildCookie(
                CookieUtils.SESSION_COOKIE, "raw-token", "/", Duration.ofDays(30), true
        );
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.isSecure()).isTrue();
        assertThat(cookie.getSameSite()).isEqualTo("Lax");
        assertThat(cookie.getPath()).isEqualTo("/");
        assertThat(cookie.getMaxAge()).isEqualTo(Duration.ofDays(30));

        ResponseCookie cleared = CookieUtils.clearCookie(CookieUtils.SESSION_COOKIE, "/", false);
        assertThat(cleared.getValue()).isEmpty();
        assertThat(cleared.getMaxAge()).isEqualTo(Duration.ZERO);
        assertThat(cleared.isSecure()).isFalse();
    }
}
