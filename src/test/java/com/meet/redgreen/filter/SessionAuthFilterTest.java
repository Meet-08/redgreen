package com.meet.redgreen.filter;

import com.meet.redgreen.features.auth.SessionPrincipal;
import com.meet.redgreen.features.auth.SessionPrincipal.AuthMethod;
import com.meet.redgreen.features.auth.SessionRepository;
import com.meet.redgreen.features.auth.SessionRepository.SessionWithUser;
import com.meet.redgreen.config.AppProperties;
import com.meet.redgreen.util.CookieUtils;
import com.meet.redgreen.util.CryptoUtils;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SessionAuthFilterTest {

    private static final Instant NOW = Instant.parse("2026-12-29T12:00:00Z");
    private static final String RAW_TOKEN = "raw-session-token-value";
    private static final String TOKEN_HASH = CryptoUtils.sha256Hex(RAW_TOKEN);

    private SessionRepository sessionRepository;
    private AppProperties properties;
    private SessionAuthFilter filter;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        sessionRepository = mock(SessionRepository.class);
        properties = new AppProperties(
                new AppProperties.GitHub(
                        1L, "cid", "csec", "wsec",
                        null, "dummy", "https://api.github.com", "https://github.com", "redgreen-app"
                ),
                "http://localhost:8080",
                "http://localhost:3000",
                false,
                Base64.getEncoder().encodeToString(new byte[32]),
                new AppProperties.Session(Duration.ofDays(30), Duration.ofDays(15), Duration.ofDays(90))
        );
        filter = new SessionAuthFilter(sessionRepository, properties, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void cookiePostWithMissingOrMismatchedOriginReturns403() throws Exception {
        SessionWithUser session = buildSession(NOW.minus(Duration.ofDays(1)), NOW.plus(Duration.ofDays(29)));
        when(sessionRepository.findActiveWithUserByTokenHash(TOKEN_HASH, NOW)).thenReturn(Optional.of(session));

        MockHttpServletRequest missingOrigin = new MockHttpServletRequest("POST", "/api/v1/auth/logout");
        missingOrigin.setCookies(new Cookie(CookieUtils.SESSION_COOKIE, RAW_TOKEN));
        MockHttpServletResponse res1 = new MockHttpServletResponse();
        MockFilterChain chain1 = new MockFilterChain();
        filter.doFilter(missingOrigin, res1, chain1);
        assertThat(res1.getStatus()).isEqualTo(403);
        assertThat(res1.getContentAsString()).contains("permission");
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();

        MockHttpServletRequest badOrigin = new MockHttpServletRequest("POST", "/api/v1/auth/logout");
        badOrigin.setCookies(new Cookie(CookieUtils.SESSION_COOKIE, RAW_TOKEN));
        badOrigin.addHeader(HttpHeaders.ORIGIN, "https://evil.example");
        MockHttpServletResponse res2 = new MockHttpServletResponse();
        filter.doFilter(badOrigin, res2, new MockFilterChain());
        assertThat(res2.getStatus()).isEqualTo(403);

        MockHttpServletRequest goodOrigin = new MockHttpServletRequest("POST", "/api/v1/auth/logout");
        goodOrigin.setCookies(new Cookie(CookieUtils.SESSION_COOKIE, RAW_TOKEN));
        goodOrigin.addHeader(HttpHeaders.ORIGIN, "http://localhost:3000");
        MockHttpServletResponse res3 = new MockHttpServletResponse();
        filter.doFilter(goodOrigin, res3, new MockFilterChain());
        assertThat(res3.getStatus()).isEqualTo(200);
        assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal())
                .isInstanceOf(SessionPrincipal.class)
                .extracting(p -> ((SessionPrincipal) p).authMethod())
                .isEqualTo(AuthMethod.COOKIE);
    }

    @Test
    void bearerPostSkipsOriginCheck() throws Exception {
        SessionWithUser session = buildSession(NOW.minus(Duration.ofDays(1)), NOW.plus(Duration.ofDays(29)));
        when(sessionRepository.findActiveWithUserByTokenHash(TOKEN_HASH, NOW)).thenReturn(Optional.of(session));

        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/v1/auth/logout");
        req.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + RAW_TOKEN);
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, new MockFilterChain());

        assertThat(res.getStatus()).isEqualTo(200);
        SessionPrincipal principal = (SessionPrincipal) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        assertThat(principal.authMethod()).isEqualTo(AuthMethod.BEARER);
    }

    @Test
    void slidingRenewalBumpsExpiryWhenUnder15DaysAndRespects90DayCap() throws Exception {
        // Case 1: created 20 days ago, expires in 10 days -> bumps to now + 30d
        SessionWithUser renewable = buildSession(NOW.minus(Duration.ofDays(20)), NOW.plus(Duration.ofDays(10)));
        when(sessionRepository.findActiveWithUserByTokenHash(TOKEN_HASH, NOW)).thenReturn(Optional.of(renewable));

        MockHttpServletRequest req1 = new MockHttpServletRequest("GET", "/api/v1/auth/me");
        req1.setCookies(new Cookie(CookieUtils.SESSION_COOKIE, RAW_TOKEN));
        MockHttpServletResponse res1 = new MockHttpServletResponse();
        filter.doFilter(req1, res1, new MockFilterChain());

        verify(sessionRepository).updateExpiry(renewable.sessionId(), NOW.plus(Duration.ofDays(30)));
        assertThat(res1.getHeader(HttpHeaders.SET_COOKIE)).contains(CookieUtils.SESSION_COOKIE + "=" + RAW_TOKEN);

        // Case 2: created 85 days ago, expires in 2 days -> capped at created + 90d (now + 5d)
        SessionRepository capRepo = mock(SessionRepository.class);
        SessionAuthFilter capFilter = new SessionAuthFilter(capRepo, properties, Clock.fixed(NOW, ZoneOffset.UTC));
        Instant created85 = NOW.minus(Duration.ofDays(85));
        SessionWithUser nearCap = buildSession(created85, NOW.plus(Duration.ofDays(2)));
        when(capRepo.findActiveWithUserByTokenHash(TOKEN_HASH, NOW)).thenReturn(Optional.of(nearCap));

        MockHttpServletRequest req2 = new MockHttpServletRequest("GET", "/api/v1/auth/me");
        req2.setCookies(new Cookie(CookieUtils.SESSION_COOKIE, RAW_TOKEN));
        MockHttpServletResponse res2 = new MockHttpServletResponse();
        capFilter.doFilter(req2, res2, new MockFilterChain());

        verify(capRepo).updateExpiry(nearCap.sessionId(), created85.plus(Duration.ofDays(90)));

        // Case 3: already at 90d cap (expires in 5d, created 85d ago) -> skips redundant DB write
        SessionRepository noWriteRepo = mock(SessionRepository.class);
        SessionAuthFilter noWriteFilter = new SessionAuthFilter(noWriteRepo, properties, Clock.fixed(NOW, ZoneOffset.UTC));
        SessionWithUser atCap = buildSession(created85, created85.plus(Duration.ofDays(90)));
        when(noWriteRepo.findActiveWithUserByTokenHash(TOKEN_HASH, NOW)).thenReturn(Optional.of(atCap));

        MockHttpServletRequest req3 = new MockHttpServletRequest("GET", "/api/v1/auth/me");
        req3.setCookies(new Cookie(CookieUtils.SESSION_COOKIE, RAW_TOKEN));
        MockHttpServletResponse res3 = new MockHttpServletResponse();
        noWriteFilter.doFilter(req3, res3, new MockFilterChain());

        verify(noWriteRepo, never()).updateExpiry(any(), any());
        assertThat(res3.getHeader(HttpHeaders.SET_COOKIE)).isNull();
    }

    @Test
    void skipsPublicEndpoints() {
        MockHttpServletRequest webhook = new MockHttpServletRequest("POST", "/webhooks/github");
        MockHttpServletRequest login = new MockHttpServletRequest("GET", "/api/v1/auth/github/login");
        MockHttpServletRequest otlpResolve = new MockHttpServletRequest("GET", "/internal/otlp/resolve");
        MockHttpServletRequest me = new MockHttpServletRequest("GET", "/api/v1/auth/me");

        assertThat(filter.shouldNotFilter(webhook)).isTrue();
        assertThat(filter.shouldNotFilter(login)).isTrue();
        assertThat(filter.shouldNotFilter(otlpResolve)).isTrue();
        assertThat(filter.shouldNotFilter(me)).isFalse();
    }

    private static SessionWithUser buildSession(Instant createdAt, Instant expiresAt) {
        return new SessionWithUser(
                UUID.randomUUID(),
                1001L,
                "alice",
                "Alice",
                "alice@example.com",
                "https://avatars.example/alice",
                createdAt,
                UUID.randomUUID(),
                createdAt,
                expiresAt
        );
    }
}
