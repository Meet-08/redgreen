package com.meet.redgreen.filter;

import com.meet.redgreen.config.AppProperties;
import com.meet.redgreen.error.AppException;
import com.meet.redgreen.features.auth.SessionPrincipal;
import com.meet.redgreen.features.auth.SessionPrincipal.AuthMethod;
import com.meet.redgreen.features.auth.SessionRepository;
import com.meet.redgreen.features.auth.SessionRepository.SessionWithUser;
import com.meet.redgreen.util.CookieUtils;
import com.meet.redgreen.util.CryptoUtils;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.server.PathContainer;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public class SessionAuthFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");
    private static final Duration RENEWAL_MIN_DELTA = Duration.ofHours(1);
    private static final List<PathPattern> PUBLIC_PATTERNS = List.of(
            PathPatternParser.defaultInstance.parse("/api/v1/auth/github/login"),
            PathPatternParser.defaultInstance.parse("/api/v1/auth/github/callback"),
            PathPatternParser.defaultInstance.parse("/api/v1/github/setup"),
            PathPatternParser.defaultInstance.parse("/webhooks/github"),
            PathPatternParser.defaultInstance.parse("/api/v1/errors"),
            // Public approvals still need optional session authentication for organization projects.
            PathPatternParser.defaultInstance.parse("/internal/otlp/resolve"),
            PathPatternParser.defaultInstance.parse("/actuator/health"),
            PathPatternParser.defaultInstance.parse("/login"),
            PathPatternParser.defaultInstance.parse("/setup/pending"),
            PathPatternParser.defaultInstance.parse("/css/**"),
            PathPatternParser.defaultInstance.parse("/js/**"),
            PathPatternParser.defaultInstance.parse("/images/**"),
            PathPatternParser.defaultInstance.parse("/favicon.svg"),
            PathPatternParser.defaultInstance.parse("/favicon.ico")
    );

    private final SessionRepository sessionRepository;
    private final AppProperties properties;
    private final Clock clock;
    private final String expectedOrigin;

    public SessionAuthFilter(SessionRepository sessionRepository, AppProperties properties, Clock clock) {
        this.sessionRepository = sessionRepository;
        this.properties = properties;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.expectedOrigin = properties.normalizedFrontendOrigin();
    }

    private static boolean isSafeMethod(String method) {
        return method != null && SAFE_METHODS.contains(method.toUpperCase());
    }

    private static Optional<ExtractedToken> extractToken(HttpServletRequest request) {
        Optional<String> cookieToken = CookieUtils.readCookie(request, CookieUtils.SESSION_COOKIE);
        if (cookieToken.isPresent()) {
            return Optional.of(new ExtractedToken(cookieToken.get(), AuthMethod.COOKIE));
        }
        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authHeader != null && authHeader.startsWith(BEARER_PREFIX)) {
            String token = authHeader.substring(BEARER_PREFIX.length()).trim();
            if (!token.isEmpty()) {
                return Optional.of(new ExtractedToken(token, AuthMethod.BEARER));
            }
        }
        return Optional.empty();
    }

    private static void writeForbidden(HttpServletResponse response) throws IOException {
        AppException.Forbidden forbidden = new AppException.Forbidden();
        response.setStatus(forbidden.status().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"error\":\"" + forbidden.publicMessage() + "\"}");
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && path.startsWith(contextPath)) {
            path = path.substring(contextPath.length());
        }
        PathContainer container = PathContainer.parsePath(path);
        for (PathPattern pattern : PUBLIC_PATTERNS) {
            if (pattern.matches(container)) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        Optional<ExtractedToken> extractedOpt = extractToken(request);
        if (extractedOpt.isEmpty()) {
            filterChain.doFilter(request, response);
            return;
        }

        ExtractedToken extracted = extractedOpt.get();
        Instant now = Instant.now(clock);
        String tokenHash = CryptoUtils.sha256Hex(extracted.token());
        Optional<SessionWithUser> sessionOpt = sessionRepository.findActiveWithUserByTokenHash(tokenHash, now);
        if (sessionOpt.isEmpty()) {
            filterChain.doFilter(request, response);
            return;
        }

        if (extracted.authMethod() == AuthMethod.COOKIE && !isSafeMethod(request.getMethod())) {
            if (!isOriginAllowed(request)) {
                writeForbidden(response);
                return;
            }
        }

        SessionWithUser session = sessionOpt.get();
        Instant effectiveExpiry = maybeRenewSession(session, extracted, now, response);

        SessionPrincipal principal = new SessionPrincipal(
                session.userId(),
                session.githubUserId(),
                session.githubLogin(),
                session.displayName(),
                session.email(),
                session.avatarUrl(),
                session.lastLoginAt(),
                session.sessionId(),
                session.sessionCreatedAt(),
                effectiveExpiry,
                extracted.authMethod()
        );
        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                principal,
                null,
                List.of(new SimpleGrantedAuthority("ROLE_USER"))
        );
        SecurityContextHolder.getContext().setAuthentication(auth);

        filterChain.doFilter(request, response);
    }

    private Instant maybeRenewSession(
            SessionWithUser session,
            ExtractedToken extracted,
            Instant now,
            HttpServletResponse response
    ) {
        AppProperties.Session cfg = properties.session();
        if (!session.sessionExpiresAt().isBefore(now.plus(cfg.slidingThreshold()))) {
            return session.sessionExpiresAt();
        }
        Instant cappedExpiry = session.sessionCreatedAt().plus(cfg.maxAge());
        Instant targetExpiry = now.plus(cfg.ttl());
        Instant newExpiry = targetExpiry.isBefore(cappedExpiry) ? targetExpiry : cappedExpiry;
        if (!newExpiry.isAfter(session.sessionExpiresAt().plus(RENEWAL_MIN_DELTA))) {
            return session.sessionExpiresAt();
        }
        sessionRepository.updateExpiry(session.sessionId(), newExpiry);
        if (extracted.authMethod() == AuthMethod.COOKIE) {
            Duration remaining = Duration.between(now, newExpiry);
            ResponseCookie cookie = CookieUtils.buildCookie(
                    CookieUtils.SESSION_COOKIE,
                    extracted.token(),
                    "/",
                    remaining,
                    properties.isCookieSecure()
            );
            response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
        }
        return newExpiry;
    }

    private boolean isOriginAllowed(HttpServletRequest request) {
        String originHeader = request.getHeader(HttpHeaders.ORIGIN);
        String candidateOrigin;
        if (originHeader != null && !originHeader.isBlank()) {
            candidateOrigin = AppProperties.extractOrigin(originHeader);
        } else {
            String refererHeader = request.getHeader(HttpHeaders.REFERER);
            candidateOrigin = AppProperties.extractOrigin(refererHeader);
        }
        return candidateOrigin != null && candidateOrigin.equals(expectedOrigin);
    }

    private record ExtractedToken(String token, AuthMethod authMethod) {
    }
}
