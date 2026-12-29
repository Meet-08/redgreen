package com.meet.redgreen.util;

import com.meet.redgreen.features.auth.AuthDtos.OAuthContext;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.http.ResponseCookie;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;

@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class CookieUtils {

    public static final String SESSION_COOKIE = "rg_session";
    public static final String OAUTH_CTX_COOKIE = "rg_oauth_ctx";

    private static final Base64.Encoder BASE64_URL = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder BASE64_URL_DECODER = Base64.getUrlDecoder();

    public static Optional<String> readCookie(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null || name == null) {
            return Optional.empty();
        }
        return Arrays.stream(cookies)
                .filter(c -> name.equals(c.getName()))
                .map(Cookie::getValue)
                .filter(v -> v != null && !v.isBlank())
                .findFirst();
    }

    public static ResponseCookie buildCookie(
            String name,
            String value,
            String path,
            Duration maxAge,
            boolean secure
    ) {
        return ResponseCookie.from(name, value)
                .httpOnly(true)
                .secure(secure)
                .sameSite("Lax")
                .path(path)
                .maxAge(maxAge)
                .build();
    }

    public static ResponseCookie clearCookie(String name, String path, boolean secure) {
        return buildCookie(name, "", path, Duration.ZERO, secure);
    }

    public static String encodeOAuthContext(OAuthContext ctx, ObjectMapper mapper) {
        try {
            byte[] json = mapper.writeValueAsBytes(ctx);
            return BASE64_URL.encodeToString(json);
        } catch (RuntimeException e) {
            throw new IllegalStateException("Failed to encode OAuth context cookie", e);
        }
    }

    public static Optional<OAuthContext> decodeOAuthContext(String raw, ObjectMapper mapper) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        try {
            byte[] json = BASE64_URL_DECODER.decode(raw);
            OAuthContext ctx = mapper.readValue(json, OAuthContext.class);
            if (ctx == null
                    || ctx.state() == null || ctx.state().isBlank()
                    || ctx.codeVerifier() == null || ctx.codeVerifier().isBlank()) {
                return Optional.empty();
            }
            return Optional.of(ctx);
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }
}
