package com.meet.redgreen.features.auth;

import com.meet.redgreen.features.auth.AuthDtos.InstallationSummary;
import com.meet.redgreen.features.auth.AuthDtos.MeResponse;
import com.meet.redgreen.features.auth.AuthDtos.OAuthContext;
import com.meet.redgreen.features.auth.AuthDtos.UserProfile;
import com.meet.redgreen.config.AppProperties;
import com.meet.redgreen.features.github.GitHubApiClient;
import com.meet.redgreen.features.github.GitHubDtos.GitHubInstallation;
import com.meet.redgreen.features.github.GitHubDtos.GitHubUser;
import com.meet.redgreen.features.github.GitHubDtos.InstallationRecord;
import com.meet.redgreen.features.github.GitHubDtos.OAuthTokenResponse;
import com.meet.redgreen.features.github.GitHubInstallationJdbcRepository;
import com.meet.redgreen.features.github.GitHubInstallationRepository;
import com.meet.redgreen.features.github.GitHubUserTokenService;
import com.meet.redgreen.util.CookieUtils;
import com.meet.redgreen.util.CryptoUtils;
import com.meet.redgreen.util.TokenCipher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    private static final String CALLBACK_PATH = "/api/v1/auth/github/callback";
    private static final Duration OAUTH_CTX_TTL = Duration.ofMinutes(10);
    private static final Pattern DIGITS_ONLY = Pattern.compile("^[0-9]+$");

    private final AppProperties properties;
    private final GitHubApiClient gitHubApiClient;
    private final UserRepository userRepository;
    private final SessionRepository sessionRepository;
    private final SessionJdbcRepository sessionJdbcRepository;
    private final GitHubInstallationRepository installationRepository;
    private final GitHubInstallationJdbcRepository installationJdbcRepository;
    private final TokenCipher tokenCipher;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final Clock clock;

    public LoginStart startLogin(String pendingInstallIdParam) {
        Long pendingInstallId = parsePendingInstallId(pendingInstallIdParam);
        String state = CryptoUtils.randomTokenBase64Url(32);
        String codeVerifier = CryptoUtils.randomTokenBase64Url(32);
        String codeChallenge = CryptoUtils.pkceChallengeS256(codeVerifier);

        OAuthContext ctx = new OAuthContext(state, codeVerifier, pendingInstallId);
        String encodedCtx = CookieUtils.encodeOAuthContext(ctx, objectMapper);
        ResponseCookie oauthCookie = CookieUtils.buildCookie(
                CookieUtils.OAUTH_CTX_COOKIE,
                encodedCtx,
                CALLBACK_PATH,
                OAUTH_CTX_TTL,
                properties.isCookieSecure()
        );

        String redirectUri = properties.backendBaseUrl() + CALLBACK_PATH;
        String authorizeUrl = UriComponentsBuilder
                .fromUriString(properties.github().oauthBaseUrl() + "/login/oauth/authorize")
                .queryParam("client_id", properties.github().clientId())
                .queryParam("redirect_uri", redirectUri)
                .queryParam("state", state)
                .queryParam("code_challenge", codeChallenge)
                .queryParam("code_challenge_method", "S256")
                .build()
                .encode()
                .toUriString();

        return new LoginStart(authorizeUrl, oauthCookie);
    }

    public CallbackResult handleCallback(String code, String state, String error, String rawOAuthCtxCookie) {
        ResponseCookie clearOAuthCookie = CookieUtils.clearCookie(
                CookieUtils.OAUTH_CTX_COOKIE,
                CALLBACK_PATH,
                properties.isCookieSecure()
        );

        if (error != null && !error.isBlank()) {
            return CallbackResult.failure(
                    properties.frontendUrl() + "/login?error=oauth_denied",
                    clearOAuthCookie
            );
        }

        Optional<OAuthContext> ctxOpt = CookieUtils.decodeOAuthContext(rawOAuthCtxCookie, objectMapper);
        if (ctxOpt.isEmpty()
                || state == null || state.isBlank()
                || !CryptoUtils.constantTimeEquals(ctxOpt.get().state(), state)) {
            return CallbackResult.failure(
                    properties.frontendUrl() + "/login?error=oauth_state",
                    clearOAuthCookie
            );
        }

        if (code == null || code.isBlank()) {
            return CallbackResult.failure(
                    properties.frontendUrl() + "/login?error=oauth_failed",
                    clearOAuthCookie
            );
        }

        OAuthContext ctx = ctxOpt.get();
        String redirectUri = properties.backendBaseUrl() + CALLBACK_PATH;

        try {
            OAuthTokenResponse tokenResponse = gitHubApiClient.exchangeCodeForToken(code, ctx.codeVerifier(), redirectUri);
            if ((tokenResponse.error() != null && !tokenResponse.error().isBlank())
                    || tokenResponse.accessToken() == null
                    || tokenResponse.accessToken().isBlank()) {
                log.warn("GitHub OAuth token exchange returned error code={}",
                        tokenResponse.error() == null ? "missing_access_token" : tokenResponse.error());
                return CallbackResult.failure(
                        properties.frontendUrl() + "/login?error=oauth_failed",
                        clearOAuthCookie
                );
            }

            // Never log or return ghu_ / ghr_; store only AES-256-GCM encrypted with AAD = session_id.
            String userAccessToken = tokenResponse.accessToken();
            String refreshToken = tokenResponse.refreshToken();
            GitHubUser ghUser = gitHubApiClient.fetchUser(userAccessToken);
            String email = gitHubApiClient.fetchPrimaryVerifiedEmail(userAccessToken);
            List<GitHubInstallation> ghInstallations = gitHubApiClient.fetchUserInstallations(userAccessToken);

            Instant now = Instant.now(clock);
            Duration ttl = properties.session().ttl();
            String rawSessionToken = CryptoUtils.randomTokenBase64Url(32);
            String tokenHash = CryptoUtils.sha256Hex(rawSessionToken);
            UUID sessionId = UUID.randomUUID();
            byte[] accessTokenEnc = tokenCipher.encrypt(sessionId, userAccessToken);
            Instant accessTokenExpiresAt = GitHubUserTokenService.computeExpiry(now, tokenResponse.expiresIn());
            byte[] refreshTokenEnc = (refreshToken != null && !refreshToken.isBlank())
                    ? tokenCipher.encrypt(sessionId, refreshToken)
                    : null;
            Instant refreshTokenExpiresAt = refreshTokenEnc != null
                    ? GitHubUserTokenService.computeExpiry(now, tokenResponse.refreshTokenExpiresIn())
                    : null;

            Set<Long> verifiedInstallationIds = transactionTemplate.execute(status -> {
                User user = userRepository.upsertByGitHubUserId(
                        ghUser.id(),
                        ghUser.login(),
                        ghUser.name(),
                        email,
                        ghUser.avatarUrl(),
                        now
                );

                Set<UUID> syncedUuids = new LinkedHashSet<>();
                Set<Long> verifiedBigInts = new HashSet<>();
                List<GitHubInstallation> validInstallations = ghInstallations.stream()
                        .filter(inst -> inst != null && inst.account() != null && inst.id() > 0 && inst.account().id() > 0)
                        .sorted(Comparator.comparingLong((GitHubInstallation inst) -> inst.account().id())
                                .thenComparingLong(GitHubInstallation::id))
                        .toList();
                for (GitHubInstallation inst : validInstallations) {
                    String normalizedType = normalizeAccountType(inst.account().type());
                    String derivedStatus = inst.suspendedAt() != null
                            ? GitHubInstallationRepository.STATUS_SUSPENDED
                            : GitHubInstallationRepository.STATUS_ACTIVE;
                    Optional<InstallationRecord> persisted = installationJdbcRepository.upsertInstallation(
                            inst.id(),
                            inst.account().id(),
                            inst.account().login(),
                            normalizedType,
                            derivedStatus
                    );
                    if (persisted.isPresent()
                            && !GitHubInstallationRepository.STATUS_DELETED.equals(persisted.get().status())) {
                        syncedUuids.add(persisted.get().id());
                        verifiedBigInts.add(persisted.get().installationId());
                    }
                }
                installationJdbcRepository.reconcileUserInstallations(user.id(), syncedUuids);
                sessionJdbcRepository.insertSessionWithTokens(
                        sessionId,
                        user.id(),
                        tokenHash,
                        now.plus(ttl),
                        now,
                        accessTokenEnc,
                        accessTokenExpiresAt,
                        refreshTokenEnc,
                        refreshTokenExpiresAt
                );
                return verifiedBigInts;
            });

            ResponseCookie sessionCookie = CookieUtils.buildCookie(
                    CookieUtils.SESSION_COOKIE,
                    rawSessionToken,
                    "/",
                    ttl,
                    properties.isCookieSecure()
            );

            String targetUrl;
            if (ctx.pendingInstallId() != null
                    && verifiedInstallationIds != null
                    && verifiedInstallationIds.contains(ctx.pendingInstallId())) {
                targetUrl = properties.frontendUrl() + "/projects/new?installation_id=" + ctx.pendingInstallId();
            } else {
                targetUrl = properties.frontendUrl() + "/dashboard";
            }

            return CallbackResult.success(targetUrl, clearOAuthCookie, sessionCookie);
        } catch (RuntimeException e) {
            log.error("GitHub OAuth callback failed", e);
            return CallbackResult.failure(
                    properties.frontendUrl() + "/login?error=oauth_failed",
                    clearOAuthCookie
            );
        }
    }

    public MeResponse getMe(SessionPrincipal principal) {
        UserProfile profile = new UserProfile(
                principal.userId(),
                principal.githubUserId(),
                principal.githubLogin(),
                principal.displayName(),
                principal.email(),
                principal.avatarUrl(),
                principal.lastLoginAt()
        );
        List<InstallationSummary> installations = installationRepository.findLinkedByUserId(principal.userId());
        return new MeResponse(profile, installations);
    }

    public ResponseCookie logout(SessionPrincipal principal) {
        sessionRepository.deleteById(principal.sessionId());
        return CookieUtils.clearCookie(CookieUtils.SESSION_COOKIE, "/", properties.isCookieSecure());
    }

    public static Long parsePendingInstallId(String raw) {
        if (raw == null || raw.isBlank() || !DIGITS_ONLY.matcher(raw.trim()).matches()) {
            return null;
        }
        try {
            long parsed = Long.parseLong(raw.trim());
            return parsed > 0 ? parsed : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static String normalizeAccountType(String rawType) {
        if (rawType != null && rawType.equalsIgnoreCase("Organization")) {
            return "ORGANIZATION";
        }
        return "USER";
    }

    public record LoginStart(String authorizeUrl, ResponseCookie oauthContextCookie) {
    }

    public record CallbackResult(
            String redirectUrl,
            ResponseCookie clearOAuthCookie,
            ResponseCookie sessionCookie
    ) {
        static CallbackResult failure(String redirectUrl, ResponseCookie clearOAuthCookie) {
            return new CallbackResult(redirectUrl, clearOAuthCookie, null);
        }

        static CallbackResult success(
                String redirectUrl,
                ResponseCookie clearOAuthCookie,
                ResponseCookie sessionCookie
        ) {
            return new CallbackResult(redirectUrl, clearOAuthCookie, sessionCookie);
        }
    }
}
